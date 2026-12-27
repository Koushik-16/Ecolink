using System.Collections.Specialized;
using System.ComponentModel;
using EcoLink.Core;
using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;
using Windows.System;
using Windows.UI.Core;

namespace EcoLink.App.Views;

/// <summary>Whom to write to.</summary>
public sealed record MessageTarget(Device Phone, PhoneNumber Number);

/// <summary>A picture or another file of a multimedia message. Its preview is loaded when it is shown.</summary>
public sealed partial class Attachment(Device phone, SmsAttachment file) : CommunityToolkit.Mvvm.ComponentModel.ObservableObject
{
    private const uint PreviewSize = 560;
    private bool _asked;
    private ImageSource? _picture;

    public string Name => file.Name.Length > 0 ? file.Name : file.MimeType.Split('/')[0] switch { "image" => "Picture", "video" => "Video", "audio" => "Sound", _ => "File" };

    public ImageSource? Picture
    {
        get
        {
            if (!_asked && file.MimeType.Split('/')[0] is "image" or "video") Load();
            return _picture;
        }
    }

    private async void Load()
    {
        _asked = true;
        try
        {
            _picture = Pictures.FromBytes(await App.Hub.ThumbnailAsync(phone, file.Id, PreviewSize), (int)PreviewSize);
            OnPropertyChanged(nameof(Picture));
        }
        catch (CoreException)
        {
            // Its name is still there.
        }
    }

    public Task SaveAsync() => App.Hub.FetchAsync(phone, file.Id);
}

public sealed record Bubble(SmsMessage Message)
{
    public IReadOnlyList<Attachment> Attachments { get; init; } = [];
    public Visibility HasText => DevicesPage.If(Message.Text.Length > 0);

    /// <summary>The same message stays on the screen, with its pictures.</summary>
    public bool Equals(Bubble? other) => other is not null
        && (Message.Id, Message.Text, Message.AtMs, Message.State) == (other.Message.Id, other.Message.Text, other.Message.AtMs, other.Message.State)
        && Attachments.Count == other.Attachments.Count;
    public override int GetHashCode() => Message.Id.GetHashCode();

    public HorizontalAlignment Side => Message.Outgoing ? HorizontalAlignment.Right : HorizontalAlignment.Left;
    public Brush Fill => Theme(Message.Outgoing ? "AccentFillColorDefaultBrush" : "ControlFillColorSecondaryBrush");
    public Brush Ink => Theme(Message.Outgoing ? "TextOnAccentFillColorPrimaryBrush" : "TextFillColorPrimaryBrush");
    public string Detail => string.Join(" · ", new[]
    {
        Message.Sender,
        DateTimeOffset.FromUnixTimeMilliseconds(Message.AtMs).LocalDateTime.ToString("g"),
        Message.State switch { "failed" => "Not sent", "sending" => "Sending…", _ => "" },
    }.Where(t => t.Length > 0));

    private static Brush Theme(string key) => (Brush)Application.Current.Resources[key];
}

public sealed partial class MessagesPage : Page
{
    private const int MaxSuggestions = 8;

    private readonly MessageList _messages = App.Hub.Messages;
    private readonly ShownList<Bubble> _bubbles = [];
    private Conversation? _open;
    /// <summary>The recipient of a new message.</summary>
    private (Device Phone, string Number)? _new;
    private bool _composing;
    private bool _sending;

    public MessagesPage()
    {
        InitializeComponent();
        SizeChanged += (_, _) => Arrange();
        Bubbles.ItemsSource = _bubbles;
        Loaded += (_, _) =>
        {
            _messages.Conversations.CollectionChanged += OnConversationsChanged;
            App.Hub.Devices.CollectionChanged += OnConversationsChanged;
            foreach (var device in App.Hub.Devices) device.PropertyChanged += OnDeviceChanged;
            Update();
        };
        Unloaded += (_, _) =>
        {
            _messages.Conversations.CollectionChanged -= OnConversationsChanged;
            App.Hub.Devices.CollectionChanged -= OnConversationsChanged;
            foreach (var device in App.Hub.Devices) device.PropertyChanged -= OnDeviceChanged;
            Show(null);
        };
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        if (e.Parameter is Device device) _chosen = device;
        if (e.Parameter is not MessageTarget(var phone, var number)) return;
        var digits = PhoneNumber.Digits(number.Number);
        var existing = _messages.Conversations.FirstOrDefault(c =>
            c.Device == phone && c.Number is { } own && PhoneNumber.Same(PhoneNumber.Digits(own), digits));
        if (existing is not null) Show(existing);
        else StartNew((phone, number.Number), number.Name);
    }

    private Device? _chosen;

    /// <summary>The phone that sends a new message.</summary>
    private Device? Phone => _chosen is { CanText: true } ? _chosen : App.Hub.Devices.FirstOrDefault(d => d.CanText);

    public static Visibility HasSeveralPhones() =>
        DevicesPage.If(App.Hub.Messages.Conversations.Select(c => c.Device).Distinct().Skip(1).Any());

    public static string PhoneOf(Device device) => device.Name;

    private void OnPhone(object sender, SelectionChangedEventArgs e)
    {
        if (Phones.SelectedItem is not Device phone || phone == Phone) return;
        _chosen = phone;
        // The number stays the same; only the other phone sends the message.
        if (_new is var (_, number)) _new = (phone, number);
    }

    private void OnDeviceChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(Device.CanText)) Update();
    }

    private void OnConversationsChanged(object? sender, NotifyCollectionChangedEventArgs e) => Update();
    private void OnSearch(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs e) => Update();

    private void Update()
    {
        var phone = Phone;
        Hint.IsOpen = phone is null;
        if (phone is null) (Hint.Title, Hint.Message) = PhoneHint.For("text messages");
        NewButton.IsEnabled = phone is not null;

        var search = Search.Text.Trim();
        var shown = search.Length == 0
            ? (object)_messages.Conversations
            : _messages.Conversations.Where(c => c.Title.Contains(search, StringComparison.CurrentCultureIgnoreCase)
                || c.LastText.Contains(search, StringComparison.CurrentCultureIgnoreCase)
                || c.Thread.Numbers.Any(n => n.Contains(search))).ToList();
        if (!ReferenceEquals(List.ItemsSource, shown)) List.ItemsSource = shown;
        if (_open is not null && !_messages.Conversations.Contains(_open)) Show(null);
        List.SelectedItem = _open;
        UpdateChat();
    }

    private const double RoomForBoth = 660;

    /// <summary>Without room for both, either the conversations or the open one are shown.</summary>
    private void Arrange()
    {
        var isNarrow = ActualWidth < RoomForBoth;
        var isChat = _composing || _open is not null;
        ListColumn.Width = isNarrow ? new GridLength(1, GridUnitType.Star) : new GridLength(300);
        ChatColumn.Width = isNarrow ? GridLength.Auto : new GridLength(1, GridUnitType.Star);
        Grid.SetColumnSpan(ListPane, isNarrow ? 2 : 1);
        Grid.SetColumn(ChatPane, isNarrow ? 0 : 1);
        Grid.SetColumnSpan(ChatPane, isNarrow ? 2 : 1);
        ListPane.Visibility = DevicesPage.If(!isNarrow || !isChat);
        ChatPane.Visibility = DevicesPage.If(!isNarrow || isChat);
        BackToList.Visibility = DevicesPage.If(isNarrow && isChat);
    }

    private void OnBackToList(object sender, RoutedEventArgs e)
    {
        Show(null);
        List.SelectedItem = null;
    }

    private void UpdateChat()
    {
        Arrange();
        var phone = _open?.Device ?? _new?.Phone;
        ChatHeader.Visibility = _composing ? Visibility.Collapsed : Visibility.Visible;
        NewHeader.Visibility = _composing ? Visibility.Visible : Visibility.Collapsed;
        var phones = App.Hub.Devices.Where(d => d.CanText).ToList();
        if (Phones.ItemsSource is not List<Device> old || !old.SequenceEqual(phones)) Phones.ItemsSource = phones;
        Phones.SelectedItem = Phone;
        Phones.Visibility = DevicesPage.If(phones.Count > 1);
        ChatTitle.Text = _open?.Title ?? (_messages.Conversations.Count > 0 ? "Choose a conversation" : "No messages");
        ChatDetail.Text = _open is null ? "" : string.Join(" · ", _open.Thread.Numbers.Where(n => n != _open.Title).Append($"on {_open.Device.Name}"));
        CallButton.Visibility = _open is { Number: not null, Device.CanCallPeople: true } ? Visibility.Visible : Visibility.Collapsed;
        OlderButton.Visibility = _open is { HasMore: true } ? Visibility.Visible : Visibility.Collapsed;
        var canWrite = _composing || _open is not null;
        Composer.Visibility = canWrite ? Visibility.Visible : Visibility.Collapsed;
        var group = _open is { Number: null };
        Draft.IsEnabled = !group;
        var sims = (_composing ? Phone : phone)?.TextSims ?? [];
        if (!ReferenceEquals(Sim.ItemsSource, sims)) (Sim.ItemsSource, Sim.SelectedIndex) = (sims, sims.Count > 0 ? 0 : -1);
        Sim.Visibility = DevicesPage.If(sims.Count > 1 && !group);
        Draft.PlaceholderText = group ? "Answer group messages on the phone" : "Message";
        SendButton.IsEnabled = !group && !_sending && (_composing ? Phone : phone) is { CanText: true };
    }

    private void Show(Conversation? conversation)
    {
        if (_open == conversation && !_composing) return;
        if (_open is not null)
        {
            _open.Messages.CollectionChanged -= OnMessagesChanged;
            _open.PropertyChanged -= OnConversationChanged;
            _messages.Close(_open);
        }
        if (_open != conversation) Draft.Text = "";
        _open = conversation;
        (_new, _composing) = (null, false);
        Problem.IsOpen = false;
        if (conversation is not null)
        {
            conversation.Messages.CollectionChanged += OnMessagesChanged;
            conversation.PropertyChanged += OnConversationChanged;
            _messages.Load(conversation);
        }
        ShowBubbles(toEnd: true);
        UpdateChat();
    }

    private void OnSelected(object sender, SelectionChangedEventArgs e)
    {
        if (List.SelectedItem is Conversation conversation) Show(conversation);
    }

    private void OnConversationChanged(object? sender, PropertyChangedEventArgs e) => UpdateChat();

    private bool _refreshing;

    /// <summary>A page of messages arrives as many changes; show them once.</summary>
    private void OnMessagesChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        if (_refreshing) return;
        _refreshing = true;
        var atEnd = Scroller.VerticalOffset >= Scroller.ScrollableHeight - 40;
        DispatcherQueue.TryEnqueue(() =>
        {
            _refreshing = false;
            ShowBubbles(atEnd);
            UpdateChat();
        });
    }

    private void ShowBubbles(bool toEnd)
    {
        var fromEnd = Scroller.ScrollableHeight - Scroller.VerticalOffset;
        _bubbles.Show(_open?.Messages.Select(m => new Bubble(m) { Attachments = m.Attachments.Select(a => new Attachment(_open.Device, a)).ToList() }).ToList() ?? []);
        Scroller.UpdateLayout();
        // Older messages are added above: stay where the user is reading.
        Scroller.ChangeView(null, toEnd ? Scroller.ScrollableHeight : Scroller.ScrollableHeight - fromEnd, null, disableAnimation: true);
    }

    private void OnOlder(object sender, RoutedEventArgs e)
    {
        if (_open is not null) _messages.LoadOlder(_open);
    }

    private async void OnAttachment(object sender, RoutedEventArgs e)
    {
        try
        {
            await ((Attachment)((FrameworkElement)sender).Tag).SaveAsync();
            App.Window.Open("transfers");
        }
        catch (CoreException error)
        {
            ShowProblem(error.Message);
        }
    }

    private void OnCall(object sender, RoutedEventArgs e)
    {
        if (_open is not { Number: { } number } chat) return;
        CallsPage.Dial(chat.Device, number);
        App.Window.Open("calls");
    }

    // ---- Writing -----------------------------------------------------------

    private void OnNew(object sender, RoutedEventArgs e) => StartNew(null, "");

    private void StartNew((Device, string)? to, string name)
    {
        Show(null);
        List.SelectedItem = null;
        _composing = true;
        _new = to;
        if (to is var (sender, _)) _chosen = sender;
        Recipient.Text = to is var (_, number) ? name.Length > 0 ? $"{name}  {number}" : number : "";
        UpdateChat();
        if (to is null) Recipient.Focus(FocusState.Programmatic);
        else Draft.Focus(FocusState.Programmatic);
    }

    private void OnRecipientTyped(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs e)
    {
        if (e.Reason != AutoSuggestionBoxTextChangeReason.UserInput) return;
        _new = null;
        sender.ItemsSource = sender.Text.Trim().Length < 2 ? null
            : PhoneNumber.Find(Phone?.PhoneBook, sender.Text).Take(MaxSuggestions).ToList();
    }

    private void OnRecipientChosen(AutoSuggestBox sender, AutoSuggestBoxSuggestionChosenEventArgs e)
    {
        var chosen = (PhoneNumber)e.SelectedItem;
        sender.Text = chosen.Label;
        if (Phone is { } phone) _new = (phone, chosen.Number);
    }

    private void OnDraftKey(object sender, KeyRoutedEventArgs e)
    {
        var shift = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift).HasFlag(CoreVirtualKeyStates.Down);
        if (e.Key != VirtualKey.Enter || shift) return;
        e.Handled = true;
        OnSend(sender, e);
    }

    private async void OnSend(object sender, RoutedEventArgs e)
    {
        var text = Draft.Text.Trim();
        if (_sending || !SendButton.IsEnabled || text.Length == 0) return;
        Problem.IsOpen = false;
        Device phone;
        string number;
        if (_open is { Number: { } known } chat) (phone, number) = (chat.Device, known);
        else if (_new is { } chosen) (phone, number) = chosen;
        else if (Phone is { } any && PhoneNumber.IsNumber(Recipient.Text)) (phone, number) = (any, Recipient.Text.Trim());
        else
        {
            ShowProblem("Choose a contact or type a phone number.");
            return;
        }
        var (from, composing) = (_open, _composing);
        _sending = true;
        UpdateChat();
        var error = await App.Hub.Messages.SendAsync(phone, number, text, Sim.Visibility == Visibility.Visible ? (Sim.SelectedItem as SimInfo)?.Id ?? "" : "");
        _sending = false;
        // The user may have opened another conversation meanwhile.
        if (_open != from || _composing != composing) error = error is null ? null : $"To {number}: {error}";
        else if (error is null) Draft.Text = "";
        if (error is not null) ShowProblem(error);
        else if (composing && _composing)
        {
            var digits = PhoneNumber.Digits(number);
            var created = _messages.Conversations.FirstOrDefault(c =>
                c.Device == phone && c.Number is { } own && PhoneNumber.Same(PhoneNumber.Digits(own), digits));
            if (created is not null) Show(created);
        }
        Update();
    }

    private void ShowProblem(string text) => (Problem.Title, Problem.IsOpen) = (text, true);
}
