using System.Collections.Specialized;
using System.ComponentModel;
using CommunityToolkit.Mvvm.ComponentModel;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Navigation;

namespace EcoLink.App.Views;

public sealed record KeypadKey(string Tone, string Letters);

/// <param name="canText">Whether the call can be declined with a message.</param>
/// <param name="hasActions">See <see cref="Device.HasDialerActions"/>.</param>
public sealed partial class CallCard(CallInfo call, bool canText, bool hasActions) : ObservableObject
{
    public CallInfo Call { get; } = call;
    /// <summary>An array in it makes two equal calls different for the compiler.</summary>
    public bool IsSame(CallCard other) => Call with { Members = [] } == other.Call with { Members = [] } && Call.Members.SequenceEqual(other.Call.Members)
        && (CanReply, CanSilence) == (other.CanReply, other.CanSilence);
    public string Title => Call.Name.Length > 0 ? Call.Name : Call.Number.Length > 0 ? Call.Number : "Unknown number";
    public string Detail => Call.State switch
    {
        "ringing" => Call.Name.Length > 0 ? $"Incoming call · {Call.Number}" : "Incoming call",
        "dialing" => "Calling…",
        "holding" => $"On hold{Time}",
        _ => $"In a call{Time}",
    };

    /// <summary>The clocks of the phone and this PC can differ a little.</summary>
    private string Time => Call.ConnectedAtMs <= 0 ? ""
        : $" · {Format.Since(Call.ConnectedAtMs):h\\:mm\\:ss}";

    public void Tick() => OnPropertyChanged(nameof(Detail));

    public Visibility CanReply => Show(Call.State == "ringing" && canText && Call.Number.Length > 0);
    public Visibility CanSilence => Show(Call.State == "ringing" && hasActions);
    public Visibility IsConference => Show(Call.Members.Length > 0);
    public Visibility Ringing => Show(Call.State == "ringing");
    public Visibility CanHold => Show(Call.CanHold && Call.State is "active" or "holding");
    public Visibility CanMerge => Show(Call.CanMerge);
    public string HoldText => Call.State == "holding" ? "Continue" : "Hold";
    public string EndText => Call.State == "ringing" ? "Decline" : "End call";

    private static Visibility Show(bool visible) => visible ? Visibility.Visible : Visibility.Collapsed;
}

public sealed record RecentCard(RecentCallInfo Call)
{
    private DateTime At => Format.Date(Call.AtMs).LocalDateTime;

    public string Kind => Call.Kind switch
    {
        "missed" => "Missed",
        "outgoing" => "Outgoing",
        "rejected" => "Declined",
        "blocked" => "Blocked",
        "voicemail" => "Voicemail",
        _ => "Incoming",
    };
    public string Glyph => Call.Kind switch { "missed" => "\uE778", "outgoing" => "\uE7F2", "rejected" or "blocked" => "\uE733", "voicemail" => "\uE77C", _ => "\uE77E" };
    public string Detail => Call.Sim.Length > 0 ? $"{Kind} · {At:g} · {Call.Sim}" : $"{Kind} · {At:g}";
    public string Duration => Call.DurationS == 0 ? "" : TimeOf(Call.DurationS);
    /// <summary>In a list that already says the day.</summary>
    public string InDay(int count) =>
        string.Join(" · ", new[] { count > 1 ? $"{Kind} ({count})" : Kind, $"{At:t}", Duration, Call.Sim }.Where(t => t.Length > 0));

    public static string TimeOf(long seconds) => seconds switch
    {
        < 60 => $"{seconds} s",
        < 3600 => $"{seconds / 60} min {seconds % 60} s",
        _ => $"{seconds / 3600} h {seconds % 3600 / 60} min",
    };

    public static string DayName(DateTime day) => (DateTime.Today - day.Date).Days switch
    {
        0 => "Today",
        1 => "Yesterday",
        _ => day.ToString("D"),
    };
}

/// <param name="Day">Above the first call of each day.</param>
public sealed record PersonCard(PhoneNumber Number, string Detail, bool HasText, string Glyph = "", string Day = "")
{
    public Visibility HasDay => DevicesPage.IfText(Day);
    public Visibility HasGlyph => DevicesPage.IfText(Glyph);
    public string Title => Number.Name.Length > 0 ? Number.Name : Number.Number.Length > 0 ? Number.Number : "Hidden number";
    public bool CanCall => Number.Number.Length > 0;
    public bool CanWrite => HasText && CanCall;
    /// <summary>What a screen reader says.</summary>
    public override string ToString() => $"{Title}, {Detail}";
}

public sealed partial class CallsPage : Page
{
    private const int MaxRecent = 200;
    private Device? _phone;
    private bool _updating;
    private const string PhoneSetting = "call_phone";
    private List<Device> _phones = [];
    private readonly ShownList<PersonCard> _people = [];
    private (Device?, object?, string) _shown;

    public CallsPage()
    {
        InitializeComponent();
        SizeChanged += (_, _) => Arrange();
        NavigationCacheMode = NavigationCacheMode.Enabled;
        People.ItemsSource = _people;
        string[] letters = ["", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ", "", "+", ""];
        Pad.ItemsSource = "123456789*0#".Zip(letters, (key, text) => new KeypadKey(key.ToString(), text)).ToList();
        Loaded += (_, _) =>
        {
            App.Hub.Devices.CollectionChanged += OnDevicesChanged;
            foreach (var device in App.Hub.Devices) device.PropertyChanged += OnDeviceChanged;
            App.Hub.CallBook.Changed += ShowPeople;
            App.Hub.DayChanged += ShowPeople;
            FindPhones();
        };
        Unloaded += (_, _) =>
        {
            App.Hub.CallBook.Changed -= ShowPeople;
            App.Hub.DayChanged -= ShowPeople;
            App.Hub.Devices.CollectionChanged -= OnDevicesChanged;
            foreach (var device in App.Hub.Devices) device.PropertyChanged -= OnDeviceChanged;
        };
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        if (e.Parameter is Device phone) _phone = phone;
        // The page is already open.
        if (IsLoaded) FindPhones();
    }

    private void OnDevicesChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        foreach (Device device in e.OldItems ?? Array.Empty<Device>()) device.PropertyChanged -= OnDeviceChanged;
        foreach (Device device in e.NewItems ?? Array.Empty<Device>()) device.PropertyChanged += OnDeviceChanged;
        FindPhones();
    }

    private void OnDeviceChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(Device.CanCallPeople) or nameof(Device.Features)) FindPhones();
        else if (e.PropertyName is nameof(Device.Calls) || (sender == _phone && e.PropertyName is nameof(Device.PhoneBook))) Update();
    }

    private void FindPhones()
    {
        var phones = App.Hub.Devices.Where(d => d.CanCallPeople).ToList();
        if (!phones.SequenceEqual(_phones))
        {
            PhonesInCall.Children.Clear();
            foreach (var phone in phones) PhonesInCall.Children.Add(new PhoneCalls(phone, named: phones.Count > 1));
        }
        _phones = phones;
        var wanted = _phone is not null && phones.Contains(_phone)
            ? _phone
            : phones.FirstOrDefault(d => d.Id == App.Hub.GetSetting(PhoneSetting)) ?? phones.FirstOrDefault();
        if (Phones.ItemsSource is not List<Device> old || !old.SequenceEqual(phones)) Phones.ItemsSource = phones;
        Phones.SelectedItem = wanted;
        Phones.Visibility = phones.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        _phone = (Device?)Phones.SelectedItem;
        Update();
    }

    private void OnPhoneChanged(object sender, SelectionChangedEventArgs e)
    {
        _phone = (Device?)Phones.SelectedItem;
        // Not when the list was only built again.
        if (_phone is not null && _phones.Count > 1 && Phones.IsDropDownOpen) App.Hub.SetSetting(PhoneSetting, _phone.Id);
        Update();
    }

    /// <summary>The phone whose call the number pad belongs to.</summary>
    private Device? PhoneInCall => _phone is { IsInCall: true } ? _phone : _phones.FirstOrDefault(d => d.IsInCall);

    private void Update()
    {
        _updating = true;
        ShowSims();
        Hint.IsOpen = _phone is null;
        if (_phone is null) (Hint.Title, Hint.Message) = PhoneHint.For("calls");
        AskButton.Visibility = DevicesPage.If(_phone is null && ToAsk is not null);
        CallNumber.IsEnabled = _phone is not null;
        ShowPeople();
        _updating = false;
    }

    // ---- SIM cards and permission ------------------------------------------

    private static string SimSetting(Device? phone) => $"sim.{phone?.Id}";

    private static SimInfo? SimOf(Device? phone)
    {
        var sims = phone?.PhoneBook?.Sims ?? [];
        return sims.FirstOrDefault(s => s.Id == App.Hub.GetSetting(SimSetting(phone))) ?? sims.FirstOrDefault();
    }

    /// <summary>Calls with the SIM card that is chosen on this page.</summary>
    public static void Dial(Device phone, string number) => App.Hub.Call(phone, "dial", SimOf(phone)?.Id ?? "", number);

    private void ShowSims()
    {
        var sims = _phone?.PhoneBook?.Sims ?? [];
        if (Sims.ItemsSource is not SimInfo[] old || !old.SequenceEqual(sims)) Sims.ItemsSource = sims;
        Sims.SelectedItem = SimOf(_phone);
        Sims.Visibility = DevicesPage.If(sims.Length > 0);
    }

    private void OnSim(object sender, SelectionChangedEventArgs e)
    {
        if (!_updating && Sims.SelectedItem is SimInfo sim) App.Hub.SetSetting(SimSetting(_phone), sim.Id);
    }

    private static Device? ToAsk => App.Hub.Devices.FirstOrDefault(d => d.CanBeAskedForCalls);

    private void OnAsk(object sender, RoutedEventArgs e)
    {
        if (ToAsk is not { } phone) return;
        App.Hub.Call(phone, "ask");
        (Hint.Title, Hint.Message) = ($"Look at {phone.Name}", "Allow calls there. This page changes by itself.");
    }

    private void DialNumber(string number)
    {
        if (_phone is not null) Dial(_phone, number);
    }

    // ---- Dialling ----------------------------------------------------------

    /// <summary>During a call, the pad answers menus such as "press 1".</summary>
    private void OnKey(object sender, RoutedEventArgs e)
    {
        var key = ((KeypadKey)((FrameworkElement)sender).Tag).Tone;
        if (PhoneInCall is { } phone) App.Hub.Call(phone, "tone", value: key);
        DialText.Text += key;
    }

    /// <summary>As on a phone: hold 0 for the + of international numbers, 2 to 9 for speed dial.</summary>
    private void OnKeyHeld(object sender, RightTappedRoutedEventArgs e)
    {
        var key = ((KeypadKey)((FrameworkElement)sender).Tag).Tone;
        if (key == "0") DialText.Text += "+";
        else if (key == "1" && _phone is { HasDialerActions: true } phone) App.Hub.Call(phone, "voicemail");
        else if (App.Hub.CallBook.ForKey(key) is { } person) DialNumber(person.Number);
        else if (CallBook.Keys.Contains(key)) SpeedTip.IsOpen = true;
    }

    private void OnErase(object sender, RoutedEventArgs e)
    {
        if (DialText.Text.Length > 0) DialText.Text = DialText.Text[..^1];
    }

    private void OnTyped(object sender, TextChangedEventArgs e) => ShowPeople();

    private void OnTextKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == Windows.System.VirtualKey.Enter) Dial();
    }

    private void OnDialClick(object sender, RoutedEventArgs e) => Dial();

    private void Dial()
    {
        var number = DialText.Text.Trim();
        if (_phone is null || !PhoneNumber.IsNumber(number)) return;
        DialNumber(number);
        DialText.Text = "";
    }

    // ---- Recent calls and contacts -----------------------------------------

    private const double RoomForBoth = 660, RoomForTabsAndKinds = 430;
    private bool _isNarrow;

    /// <summary>Without room for both, the keypad is a tab of its own.</summary>
    private void Arrange()
    {
        _isNarrow = ActualWidth < RoomForBoth;
        DialColumn.Width = _isNarrow ? GridLength.Auto : new GridLength(280);
        Grid.SetColumnSpan(DialPane, _isNarrow ? 2 : 1);
        DialPane.Margin = new Thickness(0, _isNarrow ? 56 : 0, 0, 0);
        Grid.SetColumn(ListPane, _isNarrow ? 0 : 1);
        Grid.SetColumnSpan(ListPane, _isNarrow ? 2 : 1);
        Grid.SetRow(Kinds, ActualWidth - (_isNarrow ? 72 : 376) < RoomForTabsAndKinds + (_isNarrow ? 90 : 0) ? 1 : 0);
        KeypadTab.Visibility = DevicesPage.If(_isNarrow);
        if (!_isNarrow && Tabs.SelectedItem == KeypadTab) Tabs.SelectedItem = RecentTab;
        ShowPeople();
    }

    private void OnTab(SelectorBar sender, SelectorBarSelectionChangedEventArgs e) => ShowPeople();

    private void OnKind(object sender, SelectionChangedEventArgs e) => ShowPeople();

    private async void OnPerson(object sender, ItemClickEventArgs e)
    {
        if (_phone is { } phone) await new PersonDialog(phone, ((PersonCard)e.ClickedItem).Number) { XamlRoot = XamlRoot }.ShowAsync();
    }

    /// <summary>What is typed also searches: contacts by name or number, recent calls the same way.</summary>
    private void ShowPeople()
    {
        if (Tabs is null || People is null) return;
        var isKeypad = _isNarrow && Tabs.SelectedItem == KeypadTab;
        DialPane.Visibility = DevicesPage.If(!_isNarrow || isKeypad);
        People.Visibility = DevicesPage.If(!isKeypad);
        var book = _phone?.PhoneBook;
        var search = PhoneInCall is not null ? "" : DialText.Text.Trim();
        var canText = _phone is { CanText: true };
        Kinds.Visibility = DevicesPage.If(Tabs.SelectedItem == RecentTab);
        List<PersonCard> people;
        if (Tabs.SelectedItem == ContactsTab)
        {
            people = PhoneNumber.Find(book, search).Select(n => new PersonCard(n, n.Detail, canText)).ToList();
        }
        else if (Tabs.SelectedItem == FavoritesTab)
        {
            people = App.Hub.CallBook.Favorites(book).Select(p => (Person: p, Number: new PhoneNumber(p.Name, p.Number)))
                .Where(p => p.Number.Matches(search))
                .Select(p => new PersonCard(p.Number, p.Person.Key.Length > 0 ? $"{p.Person.Number} · Speed dial {p.Person.Key}" : p.Person.Number, canText))
                .ToList();
        }
        else
        {
            var kind = (Kinds.SelectedItem as FrameworkElement)?.Tag as string ?? "";
            DateTime? day = null;
            people = kind != "blocked numbers" ? [] : (book?.Blocked ?? [])
                .Select(n => new PhoneNumber(CallBook.ContactOf(book, n)?.Name ?? "", n)).Where(n => n.Matches(search))
                .Select(n => new PersonCard(n, "Blocked", canText)).ToList();
            foreach (var group in CallBook.Recent(book, kind, search).Take(MaxRecent))
            {
                var call = group.Latest;
                var card = new RecentCard(call);
                var isNewDay = day != CallBook.DayOf(call);
                day = CallBook.DayOf(call);
                people.Add(new PersonCard(new PhoneNumber(call.Name, call.Number), card.InDay(group.Calls.Count), canText, card.Glyph,
                    isNewDay ? RecentCard.DayName(day.Value) : ""));
            }
        }
        _people.Show(people);
        // Another list starts at its top; the same one stays where the user is reading.
        var shown = (_phone, (object?)Tabs.SelectedItem, $"{(Kinds.SelectedItem as FrameworkElement)?.Tag} {search}");
        if (shown != _shown && people.Count > 0) People.ScrollIntoView(people[0]);
        _shown = shown;
        NoPeople.Visibility = people.Count == 0 && _phone is not null && !isKeypad ? Visibility.Visible : Visibility.Collapsed;
        NoPeople.Text = search.Length > 0 ? "Nothing found"
            : Tabs.SelectedItem == FavoritesTab ? "Click a person in Recent or Contacts to make them a favorite, choose a speed dial key or write a note."
            : book is null ? "Allow contacts and call history in EcoLink on the phone to see them here."
            // The phone does not say whether it has no calls or may not read them.
            : Tabs.SelectedItem != ContactsTab && book.RecentCalls.Length == 0
                ? $"No calls yet. If {_phone!.Name} has some: open its Android settings, Apps, EcoLink, Permissions, and allow \"Call logs\". Then open EcoLink there once."
            : Tabs.SelectedItem == ContactsTab && book.Contacts.Length == 0 ? $"No contacts yet. If {_phone!.Name} has some, allow contacts in the settings of EcoLink on it."
            : "Nothing here yet";
    }

    private static PersonCard PersonOf(object sender) => (PersonCard)((FrameworkElement)sender).Tag;

    private void OnCallPerson(object sender, RoutedEventArgs e) => DialNumber(PersonOf(sender).Number.Number);

    private void OnWritePerson(object sender, RoutedEventArgs e)
    {
        if (_phone is { } phone) App.Window.WriteTo(phone, PersonOf(sender).Number);
    }
}
