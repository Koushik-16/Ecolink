using Avalonia;
using Avalonia.Controls;
using Avalonia.Threading;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>The calls of all phones, for the page and for the small window. A card changes only when its call does.</summary>
public sealed class CallCards : StackPanel
{
    private sealed record Card(string Key, string State, Border View, Action Tick);

    private readonly DispatcherTimer _clock = new() { Interval = TimeSpan.FromSeconds(1) };
    private List<Card> _cards = [];

    public CallCards()
    {
        Spacing = 8;
        _clock.Tick += (_, _) => _cards.ForEach(c => c.Tick());
    }

    /// <summary>In the small window: calls that only ring have their own notification.</summary>
    public bool OnlyAnswered { get; init; }

    protected override void OnAttachedToVisualTree(VisualTreeAttachmentEventArgs e)
    {
        base.OnAttachedToVisualTree(e);
        App.Hub.CallsChanged += OnChanged;
        Update();
    }

    protected override void OnDetachedFromVisualTree(VisualTreeAttachmentEventArgs e)
    {
        App.Hub.CallsChanged -= OnChanged;
        _clock.Stop();
        base.OnDetachedFromVisualTree(e);
    }

    private void OnChanged(Device phone) => Update();

    /// <summary>Also call it when the devices change that can take a call.</summary>
    public void Update()
    {
        List<Card> cards = [];
        foreach (var phone in App.Hub.Devices.Where(d => d.Calls is not null && d.CanCallPeople && (d.IsInCall || !OnlyAnswered)))
        {
            foreach (var call in phone.Calls!.Calls)
            {
                var takers = phone.Calls.FullControl ? App.Hub.CallTakers(phone).ToList() : [];
                var state = string.Join('|', new[]
                {
                    $"{call.Name} {call.Number} {call.State} {call.ConnectedAtMs} {call.CanHold} {call.CanMerge} {phone.Label} {phone.Calls.Muted} {phone.Calls.TakenBy} {phone.HasDialerActions} {phone.CanText}",
                    string.Join(',', call.Members.Select(m => $"{m.Id}{m.Name}{m.Number}")), string.Join(',', phone.Calls.Routes.Select(r => $"{r.Id}{r.Name}{r.Active}")),
                    string.Join(',', takers.Select(t => t.Id + t.Label)), App.Hub.CallSoundNote(phone),
                });
                var key = $"{phone.Id} {call.Id}";
                cards.Add(_cards.FirstOrDefault(c => c.Key == key && c.State == state) ?? CardOf(key, state, phone, call, takers));
            }
        }
        for (var i = 0; i < cards.Count; i++)
        {
            if (i < Children.Count && Children[i] == cards[i].View) continue;
            Children.Remove(cards[i].View);
            // The changed card takes the place of the old one.
            if (i < Children.Count && cards.All(c => c.View != Children[i])) Children[i] = cards[i].View;
            else Children.Insert(i, cards[i].View);
        }
        while (Children.Count > cards.Count) Children.RemoveAt(cards.Count);
        _cards = cards;
        _clock.IsEnabled = cards.Count > 0;
    }

    private static Card CardOf(string key, string state, Device phone, CallInfo call, List<Device> takers)
    {
        var who = call.Name.Length > 0 ? call.Name : call.Number.Length > 0 ? call.Number : "Unknown number";
        var detail = Ui.Text("", "secondary");
        void Tick()
        {
            // The clocks of the phone and this PC can differ a little.
            var time = call.ConnectedAtMs <= 0 ? "" : $" · {Format.Since(call.ConnectedAtMs):h\\:mm\\:ss}";
            detail.Text = $"{call.State switch { "ringing" => "Incoming call", "dialing" => "Calling…", "holding" => "On hold", _ => "In a call" }}{time}{(call.Name.Length > 0 && call.Number.Length > 0 ? $" · {call.Number}" : "")} · {phone.Label}";
        }
        Tick();
        var hub = App.Hub;
        var calls = phone.Calls!;
        var buttons = new WrapPanel { ItemSpacing = 8, LineSpacing = 8 };
        void Add(string title, string action, string value = "", bool accent = false) => buttons.Children.Add(Ui.Button(title, () => hub.Call(phone, action, call.Id, value), accent: accent));
        if (call.State == "ringing")
        {
            Add("Answer", "answer", accent: true);
            Add("Decline", "reject");
            if (phone.HasDialerActions) Add("Silence", "silence");
            if (phone.CanText && call.Number.Length > 0)
            {
                var replies = new ComboBox { PlaceholderText = "Decline with a message", ItemsSource = hub.CallBook.Replies };
                replies.SelectionChanged += async (_, _) =>
                {
                    if (replies.SelectedItem is not string text) return;
                    if (await hub.CallBook.DeclineAsync(phone, call, text) is { } problem) App.Window.ShowDialog("The message was not sent", Ui.Text(problem), null, ("Close", null));
                };
                buttons.Children.Add(replies);
            }
        }
        else
        {
            Add("End call", "hang_up", accent: true);
            if (calls.FullControl) Add(calls.Muted ? "Unmute" : "Mute", calls.Muted ? "unmute" : "mute");
            if ((call.CanHold && call.State == "active") || call.State == "holding") Add(call.State == "holding" ? "Continue" : "Hold", call.State == "holding" ? "resume" : "hold");
            if (call.CanMerge) Add("Merge", "merge");
            if (calls.Routes.Length + takers.Count > 0) buttons.Children.Add(TransferButton(phone, calls, takers));
            foreach (var member in call.Members) buttons.Children.Add(Ui.Button($"Talk to {(member.Name.Length > 0 ? member.Name : member.Number)} alone", () => hub.Call(phone, "split", call.Id, member.Id)));
        }
        var content = new StackPanel { Spacing = 8, Children = { Ui.Text(who, "strong"), detail, buttons } };
        var note = hub.CallSoundNote(phone);
        if (note.Length > 0) content.Children.Add(Ui.Text(note, "secondary"));
        return new Card(key, state, new Border { Classes = { "card" }, Child = content }, Tick);
    }

    /// <summary>To every device and headset that can carry the sound of the call.</summary>
    private static Button TransferButton(Device phone, CallsInfo calls, List<Device> takers)
    {
        var menu = new MenuFlyout();
        void Add(string title, bool isOn, string action, string value)
        {
            var item = new MenuItem { Header = title, ToggleType = MenuItemToggleType.Radio, IsChecked = isOn };
            item.Click += (_, _) => App.Hub.Call(phone, action, value: value);
            menu.Items.Add(item);
        }
        foreach (var taker in takers) Add(taker.Label, calls.TakenBy == taker.Id, "transfer", taker.Id);
        foreach (var route in calls.Routes) Add(route.Kind == "earpiece" ? phone.Name : route.Name, route.Active, "route", route.Id);
        return new Button { Content = "Transfer call", Flyout = menu };
    }
}
