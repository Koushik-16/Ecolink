using System.Collections.Specialized;
using Avalonia.Controls;
using Avalonia.Data.Converters;
using Avalonia.Interactivity;
using Avalonia.Layout;
using Avalonia.Threading;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <param name="Name">For the title; can be empty.</param>
public sealed record WriteTo(Device Phone, string Number, string Name);

public sealed partial class MessagesPage : PageView
{
    private const double RoomForBoth = 640;

    public static readonly IValueConverter Side = new FuncValueConverter<bool, HorizontalAlignment>(outgoing => outgoing ? HorizontalAlignment.Right : HorizontalAlignment.Left);
    public static readonly IValueConverter Detail = new FuncValueConverter<SmsMessage?, string>(m => m is null ? "" : string.Join(" · ", new[]
    {
        Format.Time(m.AtMs), m.Attachments.Length > 0 ? $"{m.Attachments.Length} picture or file on the phone" : "",
        m.State switch { "sending" => "Sending…", "failed" => "Not sent", _ => "" },
    }.Where(t => t.Length > 0)));

    private Conversation? _open;
    /// <summary>A number without a conversation yet.</summary>
    private WriteTo? _new;

    public MessagesPage()
    {
        InitializeComponent();
        List.ItemsSource = Hub.Messages.Conversations;
        SizeChanged += (_, _) => Arrange();
    }

    public override void Open(object? target)
    {
        if (target is WriteTo to)
        {
            var known = Hub.Messages.Conversations.FirstOrDefault(c => c.Device == to.Phone && c.Number is { } number && PhoneNumber.Same(PhoneNumber.Digits(number), PhoneNumber.Digits(to.Number)));
            if (known is not null) Show(known);
            else Write(to);
        }
        else if (target is Device device && _open?.Device != device && Hub.Messages.Conversations.FirstOrDefault(c => c.Device == device) is { } first) Show(first);
    }

    protected override void Start()
    {
        Hub.Messages.Conversations.CollectionChanged += OnConversations;
        if (_open is not null) Hub.Messages.Load(_open);
    }

    protected override void Stop()
    {
        Hub.Messages.Conversations.CollectionChanged -= OnConversations;
        if (_open is not null) Hub.Messages.Close(_open);
    }

    private void OnConversations(object? sender, NotifyCollectionChangedEventArgs e) => UpdateSoon();

    protected override void Update()
    {
        // The phone was removed or its messages were turned off.
        if (_open is not null && !Hub.Messages.Conversations.Contains(_open)) Show(null);
        Empty.IsVisible = Hub.Messages.Conversations.Count == 0;
        Problems.Device = Empty.IsVisible ? Hub.Devices.FirstOrDefault(d => d.Kind == DeviceKind.Phone && !d.CanText) : null;
        Arrange();
    }

    private void Arrange()
    {
        var narrow = Bounds.Width < RoomForBoth;
        var chats = _open is not null || _new is not null;
        Parts.ColumnDefinitions = new ColumnDefinitions(narrow ? "*" : "300,*");
        Grid.SetColumn(ChatPart, narrow ? 0 : 1);
        ListPart.IsVisible = !narrow || !chats;
        ChatPart.IsVisible = chats;
        BackButton.IsVisible = narrow;
    }

    private void OnSelected(object? sender, SelectionChangedEventArgs e)
    {
        if (List.SelectedItem is Conversation conversation && conversation != _open) Show(conversation);
    }

    private void Show(Conversation? conversation)
    {
        if (_open is not null)
        {
            Hub.Messages.Close(_open);
            _open.Messages.CollectionChanged -= OnMessages;
            _open.PropertyChanged -= OnConversationChanged;
        }
        (_open, _new) = (conversation, null);
        List.SelectedItem = conversation;
        Note.Text = "";
        Messages.ItemsSource = conversation?.Messages;
        if (conversation is not null)
        {
            ChatTitle.Text = conversation.Title;
            conversation.Messages.CollectionChanged += OnMessages;
            conversation.PropertyChanged += OnConversationChanged;
            Hub.Messages.Load(conversation);
            OlderButton.IsVisible = conversation.HasMore;
            Box.IsEnabled = SendButton.IsEnabled = conversation.Number is not null;
            if (conversation.Number is null) Note.Text = "Answer groups on the phone.";
        }
        Arrange();
        ToEnd();
    }

    private void Write(WriteTo to)
    {
        Show(null);
        _new = to;
        ChatTitle.Text = to.Name.Length > 0 ? to.Name : to.Number;
        OlderButton.IsVisible = false;
        Box.IsEnabled = SendButton.IsEnabled = true;
        Arrange();
        Box.Focus();
    }

    private void OnConversationChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(Conversation.HasMore)) OlderButton.IsVisible = _open?.HasMore == true;
    }

    private void OnMessages(object? sender, NotifyCollectionChangedEventArgs e)
    {
        // Older ones are added at the top, where the user reads.
        if (e.Action == NotifyCollectionChangedAction.Add && e.NewStartingIndex == _open?.Messages.Count - 1) ToEnd();
    }

    private void ToEnd() => Dispatcher.UIThread.Post(Scroll.ScrollToEnd, DispatcherPriority.Background);

    private void OnBack(object? sender, RoutedEventArgs e) => Show(null);

    private void OnOlder(object? sender, RoutedEventArgs e)
    {
        if (_open is not null) Hub.Messages.LoadOlder(_open);
    }

    private void OnNew(object? sender, RoutedEventArgs e)
    {
        var phones = Hub.Devices.Where(d => d.CanText).ToList();
        if (phones.Count == 0)
        {
            App.Window.ShowDialog("No phone can send it now", Ui.Text("Connect a phone that allows text messages in EcoLink."), null, ("Close", null));
            return;
        }
        var from = new ComboBox { ItemsSource = phones.Select(p => p.Label).ToList(), SelectedIndex = 0, IsVisible = phones.Count > 1 };
        var box = new AutoCompleteBox
        {
            PlaceholderText = "Name or number", FilterMode = AutoCompleteFilterMode.None, MinimumPrefixLength = 2,
            AsyncPopulator = (text, _) => Task.FromResult(PhoneNumber.Find(phones[Math.Max(from.SelectedIndex, 0)].PhoneBook, text ?? "").Take(20).Cast<object>()),
        };
        App.Window.ShowDialog("New message", new StackPanel { Spacing = 8, Children = { from, box } }, null, ("Write", () =>
        {
            var number = box.SelectedItem as PhoneNumber ?? new PhoneNumber("", (box.Text ?? "").Trim());
            if (!PhoneNumber.IsNumber(number.Number)) return true;
            Open(new WriteTo(phones[Math.Max(from.SelectedIndex, 0)], number.Number, number.Name));
            return false;
        }), ("Cancel", null));
        box.Focus();
    }

    private async void OnSend(object? sender, RoutedEventArgs e)
    {
        var (phone, number) = _open is not null ? (_open.Device, _open.Number) : (_new?.Phone, _new?.Number);
        if (phone is null || number is null || Box.Text is not { } text || text.Trim().Length == 0) return;
        Box.Text = "";
        Note.Text = "Sending…";
        var problem = await Hub.Messages.SendAsync(phone, number, text);
        Note.Text = problem ?? "";
        if (problem is null) return;
        // The text is not lost.
        if (string.IsNullOrEmpty(Box.Text)) Box.Text = text;
    }
}
