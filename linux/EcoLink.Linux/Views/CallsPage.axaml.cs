using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Threading;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <param name="Day">Above the first call of each day.</param>
public sealed record PersonCard(PhoneNumber Number, string Detail, bool HasText, bool IsFavorite, string Shape, string Day = "")
{
    public Geometry? Icon => Ui.Shape(Shape);
    public string Title => Number.Name.Length > 0 ? Number.Name : Number.Number.Length > 0 ? Number.Number : "Hidden number";
    public bool CanCall => Number.Number.Length > 0;
    public bool CanWrite => HasText && CanCall;
    public string StarText => IsFavorite ? "Remove from the favorites" : "Add to the favorites";
}

public sealed partial class CallsPage : PageView
{
    private const int MaxRecent = 200;
    private readonly ShownList<PersonCard> _people = [];
    private readonly DispatcherTimer _clock = new() { Interval = TimeSpan.FromSeconds(1) };
    private readonly List<Action> _ticks = [];
    private List<Device> _phones = [];
    private Device? _phone;
    private bool _updating;
    private string _shownCalls = "";

    public CallsPage()
    {
        InitializeComponent();
        People.ItemsSource = _people;
        _clock.Tick += (_, _) => _ticks.ForEach(t => t());
        foreach (var key in "123456789*0#")
        {
            var button = new Button { Content = $"{key}", Width = 72, Height = 44, Margin = new(0, 0, 4, 4), HorizontalContentAlignment = Avalonia.Layout.HorizontalAlignment.Center };
            button.Click += (_, _) =>
            {
                // During a call, the pad answers menus such as "press 1".
                if (_phones.FirstOrDefault(p => p.IsInCall) is { } phone) Hub.Call(phone, "tone", value: $"{key}");
                Number.Text += key;
            };
            Pad.Children.Add(button);
        }
    }

    public override void Open(object? target)
    {
        if (target is not Device phone) return;
        _phone = phone;
        UpdateSoon();
    }

    protected override void Start()
    {
        Hub.CallBook.Changed += UpdateSoon;
        Hub.DayChanged += UpdateSoon;
        _clock.Start();
    }

    protected override void Stop()
    {
        Hub.CallBook.Changed -= UpdateSoon;
        Hub.DayChanged -= UpdateSoon;
        _clock.Stop();
    }

    protected override bool Follows(Device device, string? property) =>
        property is nameof(Device.Features) or nameof(Device.IsConnected) or nameof(Device.Calls) or nameof(Device.PhoneBook);

    protected override void Update()
    {
        _updating = true;
        _phones = Hub.Devices.Where(d => d.CanCallPeople).ToList();
        if (_phone is null || !_phones.Contains(_phone)) _phone = _phones.FirstOrDefault(p => p.Id == Hub.GetSetting("call_phone")) ?? _phones.FirstOrDefault();
        Phones.ItemsSource = _phones.Select(p => p.Label).ToList();
        Phones.SelectedIndex = _phone is null ? -1 : _phones.IndexOf(_phone);
        Phones.IsVisible = _phones.Count > 1;
        var sims = _phone?.PhoneBook?.Sims ?? [];
        Sims.ItemsSource = sims.Select(s => s.Name).ToList();
        Sims.SelectedIndex = Array.IndexOf(sims, SimOf(_phone));
        Sims.IsVisible = sims.Length > 0;
        DialButton.IsEnabled = _phone is not null;
        Problems.Device = _phone ?? Hub.Devices.FirstOrDefault(d => d.Kind == DeviceKind.Phone);
        _updating = false;
        ShowCalls();
        ShowPeople();
    }

    private void OnPhone(object? sender, SelectionChangedEventArgs e)
    {
        if (_updating || Phones.SelectedIndex < 0) return;
        _phone = _phones[Phones.SelectedIndex];
        Hub.SetSetting("call_phone", _phone.Id);
        UpdateSoon();
    }

    // ---- SIM cards ---------------------------------------------------------

    private static string SimSetting(Device? phone) => $"sim.{phone?.Id}";

    private static SimInfo? SimOf(Device? phone)
    {
        var sims = phone?.PhoneBook?.Sims ?? [];
        return sims.FirstOrDefault(s => s.Id == App.Hub.GetSetting(SimSetting(phone))) ?? sims.FirstOrDefault();
    }

    private void OnSim(object? sender, SelectionChangedEventArgs e)
    {
        if (!_updating && Sims.SelectedIndex >= 0 && _phone?.PhoneBook is { } book) Hub.SetSetting(SimSetting(_phone), book.Sims[Sims.SelectedIndex].Id);
    }

    /// <summary>Calls with the SIM card that is chosen on this page.</summary>
    public static void Dial(Device phone, string number) => App.Hub.Call(phone, "dial", SimOf(phone)?.Id ?? "", number);

    // ---- Calls now ---------------------------------------------------------

    private void ShowCalls()
    {
        var running = _phones.SelectMany(p => (p.Calls?.Calls ?? []).Select(c => (Phone: p, Call: c))).ToList();
        var state = string.Join('|', running.Select(r => $"{r.Phone.Id}{r.Call}{r.Phone.Calls!.Muted}{string.Join(',', r.Phone.Calls.Routes.Select(o => $"{o.Id}{o.Active}"))}"));
        if (state == _shownCalls) return;
        _shownCalls = state;
        Calls.Children.Clear();
        _ticks.Clear();
        foreach (var (phone, call) in running) Calls.Children.Add(CardOf(phone, call));
    }

    private Border CardOf(Device phone, CallInfo call)
    {
        var who = call.Name.Length > 0 ? call.Name : call.Number.Length > 0 ? call.Number : "Unknown number";
        var detail = Ui.Text("", "secondary");
        void Tick()
        {
            // The clocks of the phone and this PC can differ a little.
            var time = call.ConnectedAtMs <= 0 ? "" : $" · {Format.Since(call.ConnectedAtMs):h\\:mm\\:ss}";
            detail.Text = $"{call.State switch { "ringing" => "Incoming call", "dialing" => "Calling…", "holding" => "On hold", _ => "In a call" }}{time} · {phone.Label}";
        }
        Tick();
        _ticks.Add(Tick);
        var buttons = new WrapPanel { ItemSpacing = 8, LineSpacing = 8 };
        void Add(string title, string action, string value = "", bool accent = false) => buttons.Children.Add(Ui.Button(title, () => Hub.Call(phone, action, call.Id, value), accent: accent));
        if (call.State == "ringing")
        {
            Add("Answer", "answer", accent: true);
            Add("Decline", "reject");
            if (phone.HasDialerActions) Add("Silence", "silence");
            if (phone.CanText && call.Number.Length > 0)
            {
                var replies = new ComboBox { PlaceholderText = "Decline with a message", ItemsSource = Hub.CallBook.Replies };
                replies.SelectionChanged += async (_, _) =>
                {
                    if (replies.SelectedItem is not string text) return;
                    if (await Hub.CallBook.DeclineAsync(phone, call, text) is { } problem) App.Window.ShowDialog("The message was not sent", Ui.Text(problem), null, ("Close", null));
                };
                buttons.Children.Add(replies);
            }
        }
        else
        {
            Add("End call", "hang_up", accent: true);
            if (phone.Calls!.FullControl) Add(phone.Calls.Muted ? "Unmute" : "Mute", phone.Calls.Muted ? "unmute" : "mute");
            if (call.CanHold && call.State is "active" or "holding") Add(call.State == "holding" ? "Continue" : "Hold", call.State == "holding" ? "resume" : "hold");
            if (call.CanMerge) Add("Merge", "merge");
            foreach (var route in phone.Calls.Routes.Where(r => !r.Active)) Add(route.Name, "route", route.Id);
            foreach (var member in call.Members) buttons.Children.Add(Ui.Button($"Talk to {(member.Name.Length > 0 ? member.Name : member.Number)} alone", () => Hub.Call(phone, "split", call.Id, member.Id)));
        }
        return new Border { Classes = { "card" }, Child = new StackPanel { Spacing = 8, Children = { Ui.Text(who, "strong"), detail, buttons } } };
    }

    // ---- Dialling ----------------------------------------------------------

    private void OnPad(object? sender, RoutedEventArgs e) => Pad.IsVisible = !Pad.IsVisible;
    private void OnDial(object? sender, RoutedEventArgs e) => Dial();
    private void OnTyped(object? sender, TextChangedEventArgs e) => ShowPeople();
    private void OnTab(object? sender, RoutedEventArgs e) => ShowPeople();

    private void OnNumberKey(object? sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter) Dial();
    }

    private void Dial()
    {
        var number = (Number.Text ?? "").Trim();
        if (_phone is null || !PhoneNumber.IsNumber(number)) return;
        Dial(_phone, number);
        Number.Text = "";
    }

    // ---- People ------------------------------------------------------------

    /// <summary>What is typed also searches.</summary>
    private void ShowPeople()
    {
        // The buttons report their first state while the page is still being made.
        if (Empty is null || ContactsTab is null) return;
        var book = _phone?.PhoneBook;
        var search = (Number.Text ?? "").Trim();
        var canText = _phone is { CanText: true };
        var favorites = Hub.CallBook.Favorites(book);
        bool IsFavorite(string number) => favorites.Any(f => PhoneNumber.Same(PhoneNumber.Digits(f.Number), PhoneNumber.Digits(number)));
        List<PersonCard> people = [];
        if (ContactsTab.IsChecked == true) people = PhoneNumber.Find(book, search).Select(n => new PersonCard(n, n.Detail, canText, IsFavorite(n.Number), "Person")).ToList();
        else if (FavoritesTab.IsChecked == true)
        {
            people = favorites.Select(f => new PhoneNumber(f.Name, f.Number)).Where(n => n.Matches(search)).Select(n => new PersonCard(n, n.Number, canText, true, "Star")).ToList();
        }
        else
        {
            DateTime? day = null;
            foreach (var group in CallBook.Recent(book, MissedTab.IsChecked == true ? "missed" : "", search).Take(MaxRecent))
            {
                var call = group.Latest;
                var isNewDay = day != CallBook.DayOf(call);
                day = CallBook.DayOf(call);
                var (kind, shape) = call.Kind switch
                {
                    "missed" => ("Missed", "Missed"), "outgoing" => ("Outgoing", "Outgoing"), "rejected" => ("Declined", "HangUp"),
                    "blocked" => ("Blocked", "HangUp"), "voicemail" => ("Voicemail", "Incoming"), _ => ("Incoming", "Incoming"),
                };
                var detail = string.Join(" · ", new[]
                {
                    group.Calls.Count > 1 ? $"{kind} ({group.Calls.Count})" : kind, $"{Format.Date(call.AtMs).LocalDateTime:t}",
                    call.DurationS switch { 0 => "", < 60 => $"{call.DurationS} s", _ => $"{call.DurationS / 60} min" }, call.Sim,
                }.Where(t => t.Length > 0));
                people.Add(new PersonCard(new PhoneNumber(call.Name, call.Number), detail, canText, IsFavorite(call.Number), shape, isNewDay ? DayName(day.Value) : ""));
            }
        }
        _people.Show(people);
        Empty.IsVisible = people.Count == 0;
        Empty.Text = _phone is null ? "Connect a phone that allows calls in EcoLink."
            : search.Length > 0 ? "Nothing found"
            : book is null ? $"Allow contacts and call history in EcoLink on {_phone.Name} to see them here."
            : FavoritesTab.IsChecked == true ? "Press the star of a person to find them here."
            : "Nothing here yet";
    }

    private static string DayName(DateTime day) => (DateTime.Today - day).Days switch { 0 => "Today", 1 => "Yesterday", _ => day.ToString("D") };

    private static PersonCard PersonOf(object? sender) => (PersonCard)((Control)sender!).DataContext!;

    private void OnCall(object? sender, RoutedEventArgs e)
    {
        if (_phone is not null) Dial(_phone, PersonOf(sender).Number.Number);
    }

    private void OnWrite(object? sender, RoutedEventArgs e)
    {
        var number = PersonOf(sender).Number;
        if (_phone is not null) App.Window.Open("messages", new WriteTo(_phone, number.Number, number.Name));
    }

    private void OnStar(object? sender, RoutedEventArgs e)
    {
        var card = PersonOf(sender);
        Hub.CallBook.Save(Hub.CallBook.Get(card.Number.Number, card.Number.Name) with { IsFavorite = !card.IsFavorite });
    }
}
