using System.ComponentModel;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace EcoLink.App.Views;

/// <summary>The current calls of one phone. Several phones can have calls at the same time.</summary>
public sealed partial class PhoneCalls : UserControl
{
    private readonly bool _named;
    private readonly DispatcherTimer _clock = new() { Interval = TimeSpan.FromSeconds(1) };

    /// <param name="named">Whether to say which phone it is.</param>
    public PhoneCalls(Device phone, bool named)
    {
        Phone = phone;
        _named = named;
        InitializeComponent();
        PhoneName.Text = $"On {phone.Name}";
        Current.ItemsSource = _cards;
        Loaded += (_, _) =>
        {
            Phone.PropertyChanged += OnChanged;
            _clock.Tick += OnClock;
            Update();
        };
        Unloaded += (_, _) =>
        {
            Phone.PropertyChanged -= OnChanged;
            _clock.Tick -= OnClock;
            _clock.Stop();
        };
    }

    public Device Phone { get; }
    private readonly ShownList<CallCard> _cards = [];
    private string _shownRoutes = "";

    private void OnChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(Device.Calls)) Update();
    }

    private void Update()
    {
        var calls = Phone.Calls;
        var any = calls is { Calls.Length: > 0 };
        Visibility = DevicesPage.If(any);
        PhoneName.Visibility = DevicesPage.If(_named);
        // The same card again if nothing changed, so that no button moves away before it is pressed.
        _cards.Show((calls?.Calls ?? []).Select(c => new CallCard(c, Phone.CanText || calls!.FullControl && Phone.HasDialerActions, Phone.HasDialerActions))
            .Select(card => _cards.FirstOrDefault(old => old.IsSame(card)) ?? card).ToList());
        if (any) _clock.Start();
        else _clock.Stop();
        Controls.Visibility = DevicesPage.If(calls is { FullControl: true } && Phone.IsInCall);
        Mute.IsChecked = calls?.Muted == true;
        ShowRoutes(calls);
    }

    /// <summary>A call can move to everything the phone can use for its sound.</summary>
    private void ShowRoutes(CallsInfo? calls)
    {
        var routes = calls?.Routes ?? [];
        var takers = calls is { FullControl: true } ? App.Hub.CallTakers(Phone).ToList() : [];
        var note = App.Hub.CallSoundNote(Phone);
        CallNote.Text = note.Length > 0 ? note : calls is { FullControl: false }
            ? $"To transfer, hold or mute calls from here, make EcoLink the phone app in its settings on {Phone.Name}."
            : "A call can be transferred to headphones and other Bluetooth devices that are connected to the phone.";
        CallNote.Visibility = DevicesPage.If(calls is { Calls.Length: > 0 });
        Transfer.Visibility = DevicesPage.If(routes.Length + takers.Count > 0);
        // An open menu must not change while the user chooses.
        var shown = string.Join('|', routes.Select(r => $"{r.Id} {r.Name} {r.Active}").Concat(takers.Select(t => $"{t.Id} {t.Name}")).Append(calls?.TakenBy ?? ""));
        if (shown == _shownRoutes) return;
        _shownRoutes = shown;
        TransferMenu.Items.Clear();
        foreach (var taker in takers)
        {
            var item = new RadioMenuFlyoutItem { Text = taker.Name, IsChecked = calls!.TakenBy == taker.Id, GroupName = "route" };
            item.Click += (_, _) => App.Hub.Call(Phone, "transfer", value: taker.Id);
            TransferMenu.Items.Add(item);
        }
        foreach (var route in routes)
        {
            var item = new RadioMenuFlyoutItem { Text = route.Kind == "earpiece" ? Phone.Name : route.Name, IsChecked = route.Active, GroupName = "route" };
            item.Click += (_, _) => App.Hub.Call(Phone, "route", value: route.Id);
            TransferMenu.Items.Add(item);
        }
    }

    private void OnClock(object? sender, object e)
    {
        foreach (var card in _cards) card.Tick();
    }

    // ---- Declining with a message ------------------------------------------

    private void OnReplyLoaded(object sender, RoutedEventArgs e)
    {
        var button = (DropDownButton)sender;
        var call = ((CallCard)button.Tag).Call;
        var menu = new MenuFlyout();
        void Add(string text, Action action)
        {
            var item = new MenuFlyoutItem { Text = text };
            item.Click += (_, _) => action();
            menu.Items.Add(item);
        }
        foreach (var reply in App.Hub.CallBook.Replies) Add(reply, () => Decline(call, reply));
        menu.Items.Add(new MenuFlyoutSeparator());
        Add("Write a message…", () =>
        {
            App.Hub.Call(Phone, "reject", call.Id);
            App.Window.WriteTo(Phone, new PhoneNumber(call.Name, call.Number));
        });
        Add("Change these messages…", ChangeReplies);
        button.Flyout = menu;
    }

    private async void Decline(CallInfo call, string text)
    {
        if (await App.Hub.CallBook.DeclineAsync(Phone, call, text) is not { } problem || XamlRoot is null) return;
        await new ContentDialog { XamlRoot = XamlRoot, Title = "The message was not sent", Content = problem, CloseButtonText = "Close" }.ShowAsync();
    }

    private async void ChangeReplies()
    {
        var text = new TextBox { AcceptsReturn = true, Header = "One message in each line", MinHeight = 160, Width = 400, TextWrapping = TextWrapping.Wrap, Text = string.Join('\r', App.Hub.CallBook.Replies) };
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot, Title = "Messages for declined calls", Content = text,
            PrimaryButtonText = "Save", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary,
        };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary) App.Hub.CallBook.Replies = text.Text.Split('\r', '\n');
    }

    private void Call(string action, object sender) =>
        App.Hub.Call(Phone, action, ((CallCard)((FrameworkElement)sender).Tag).Call.Id);

    private static string StateOf(object sender) => ((CallCard)((FrameworkElement)sender).Tag).Call.State;

    /// <summary>In the small window, the buttons are below the name.</summary>
    private void OnCardLoaded(object sender, RoutedEventArgs e)
    {
        var card = (Grid)sender;
        // It comes again when the card is used again.
        if (card.RowDefinitions.Count == 0) WrapRow.MoveBelow(card, (FrameworkElement)card.Children[1], 560);
    }

    private void OnSilence(object sender, RoutedEventArgs e) => Call("silence", sender);

    /// <summary>One person of a conference can be taken out of it.</summary>
    private void OnMembersLoaded(object sender, RoutedEventArgs e)
    {
        var button = (DropDownButton)sender;
        var menu = new MenuFlyout();
        foreach (var member in ((CallCard)button.Tag).Call.Members)
        {
            var item = new MenuFlyoutItem { Text = $"Talk to {(member.Name.Length > 0 ? member.Name : member.Number)} alone" };
            item.Click += (_, _) => App.Hub.Call(Phone, "split", member.Id);
            menu.Items.Add(item);
        }
        button.Flyout = menu;
    }

    private void OnAnswer(object sender, RoutedEventArgs e) => Call("answer", sender);
    private void OnMerge(object sender, RoutedEventArgs e) => Call("merge", sender);
    private void OnHangUp(object sender, RoutedEventArgs e) => Call(StateOf(sender) == "ringing" ? "reject" : "hang_up", sender);
    private void OnHold(object sender, RoutedEventArgs e) => Call(StateOf(sender) == "holding" ? "resume" : "hold", sender);
    private void OnMute(object sender, RoutedEventArgs e) => App.Hub.Call(Phone, Mute.IsChecked == true ? "mute" : "unmute");
}
