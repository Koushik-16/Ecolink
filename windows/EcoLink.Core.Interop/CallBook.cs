using System.Text.Json;

namespace EcoLink.Core;

/// <summary>What the user keeps about a number on this PC.</summary>
/// <param name="Key">Speed dial: 2 to 9, or empty.</param>
public sealed record CallPerson(string Number, string Name, bool IsFavorite = false, string Key = "", string Note = "")
{
    internal bool IsEmpty => !IsFavorite && Key.Length == 0 && Note.Length == 0;
}

public sealed record CallReminder(string Id, string DeviceId, string Number, string Name, long AtMs)
{
    public DateTimeOffset At => Format.Date(AtMs);
}

/// <summary>Calls with the same person that follow each other on one day.</summary>
public sealed record CallGroup(IReadOnlyList<RecentCallInfo> Calls)
{
    public RecentCallInfo Latest => Calls[0];
}

/// <summary>Favorites, speed dial, notes and reminders, and views of the call history.</summary>
public sealed class CallBook
{
    private const string PeopleSetting = "call_people";
    private const string ReminderSetting = "call_reminders";
    private const string ReplySetting = "call_replies";
    /// <summary>As on phones, 1 is for the voice mail.</summary>
    public static readonly IReadOnlyList<string> Keys = ["2", "3", "4", "5", "6", "7", "8", "9"];
    private static readonly string[] UsualReplies =
        ["I can't talk right now. I'll call you back.", "I'll call you later.", "I'm on my way.", "Please send me a message."];

    private readonly DeviceHub _hub;
    private readonly List<CallPerson> _people;
    private readonly List<CallReminder> _reminders;

    internal CallBook(DeviceHub hub)
    {
        _hub = hub;
        _people = Load<CallPerson>(PeopleSetting);
        _reminders = Load<CallReminder>(ReminderSetting);
    }

    public event Action? Changed;
    /// <summary>It is time to call back.</summary>
    public event Action<CallReminder>? Due;

    // ---- People ------------------------------------------------------------

    /// <summary>The favorites of the phone and those kept on this PC.</summary>
    public IReadOnlyList<CallPerson> Favorites(PhoneBookInfo? book)
    {
        var starred = (book?.Contacts ?? []).Where(c => c is { Starred: true, Numbers.Length: > 0 }).Select(c => Get(c.Numbers[0], c.Name)).ToList();
        return [.. starred.Concat(_people.Where(p => p.IsFavorite && !starred.Any(s => IsSame(s.Number, p.Number))))
            .OrderBy(p => p.Name, StringComparer.CurrentCultureIgnoreCase)];
    }

    public static ContactInfo? ContactOf(PhoneBookInfo? book, string number) =>
        number.Length == 0 ? null : (book?.Contacts ?? []).FirstOrDefault(c => c.Numbers.Any(n => IsSame(n, number)));

    public static bool IsBlocked(PhoneBookInfo? book, string number) => (book?.Blocked ?? []).Any(n => IsSame(n, number));

    public CallPerson Get(string number, string name = "")
    {
        var known = Find(number);
        if (known is null) return new CallPerson(number, name);
        return name.Length > 0 ? known with { Name = name } : known;
    }

    internal IEnumerable<CallPerson> People => _people;

    public CallPerson? ForKey(string key) => _people.FirstOrDefault(p => p.Key == key);

    public void Save(CallPerson person)
    {
        _people.RemoveAll(p => p.Number == person.Number || IsSame(p.Number, person.Number));
        // A key calls one person only.
        if (person.Key.Length > 0 && ForKey(person.Key) is { } other)
        {
            _people.Remove(other);
            var without = other with { Key = "" };
            if (!without.IsEmpty) _people.Add(without);
        }
        if (!person.IsEmpty) _people.Add(person);
        Store(PeopleSetting, _people);
    }

    private CallPerson? Find(string number) => _people.FirstOrDefault(p => p.Number == number || IsSame(p.Number, number));

    // ---- Reminders ---------------------------------------------------------

    public IEnumerable<CallReminder> Reminders => _reminders.OrderBy(r => r.AtMs);

    /// <summary>One reminder for each number: a new time replaces the old one.</summary>
    public void Remind(string deviceId, string number, string name, DateTimeOffset at)
    {
        _reminders.RemoveAll(r => IsSame(r.Number, number));
        _reminders.Add(new CallReminder(Guid.NewGuid().ToString("N"), deviceId, number, name, at.ToUnixTimeMilliseconds()));
        Store(ReminderSetting, _reminders);
    }

    public void Forget(CallReminder reminder)
    {
        if (_reminders.RemoveAll(r => r.Id == reminder.Id) > 0) Store(ReminderSetting, _reminders);
    }

    /// <summary>Call it regularly. What was due while EcoLink was closed comes first.</summary>
    public void Check(DateTimeOffset now)
    {
        foreach (var reminder in Reminders.Where(r => r.At <= now).ToList())
        {
            Forget(reminder);
            Due?.Invoke(reminder);
        }
    }

    // ---- Declining with a message ------------------------------------------

    public IReadOnlyList<string> Replies
    {
        get => Load<string>(ReplySetting) is { Count: > 0 } own ? own : UsualReplies;
        set => Store(ReplySetting, value.Select(r => r.Trim()).Where(r => r.Length > 0).ToList());
    }

    /// <summary>Returns what went wrong, or null.</summary>
    public async Task<string?> DeclineAsync(Device phone, CallInfo call, string text)
    {
        if (!phone.CanText)
        {
            _hub.Call(phone, "reject_text", call.Id, text);
            return null;
        }
        _hub.Call(phone, "reject", call.Id);
        return await _hub.Messages.SendAsync(phone, call.Number, text);
    }

    // ---- History -----------------------------------------------------------

    /// <param name="kind">incoming, outgoing, missed, or empty for all.</param>
    /// <param name="search">A name or digits; digits also find names, like on the keys of a phone.</param>
    public static IReadOnlyList<CallGroup> Recent(PhoneBookInfo? book, string kind = "", string search = "")
    {
        var groups = new List<List<RecentCallInfo>>();
        foreach (var call in (book?.RecentCalls ?? []).Where(c => kind.Length == 0 || c.Kind == kind))
        {
            if (!new PhoneNumber(call.Name, call.Number).Matches(search)) continue;
            if (groups is [.., [var last, ..] group] && IsSame(last.Number, call.Number) && last.Kind == call.Kind && DayOf(last) == DayOf(call))
            {
                group.Add(call);
            }
            else
            {
                groups.Add([call]);
            }
        }
        return [.. groups.Select(g => new CallGroup(g))];
    }

    public static IReadOnlyList<RecentCallInfo> With(PhoneBookInfo? book, string number) =>
        [.. (book?.RecentCalls ?? []).Where(c => IsSame(c.Number, number))];

    public static DateTime DayOf(RecentCallInfo call) => Format.Date(call.AtMs).LocalDateTime.Date;

    /// <summary>Hidden numbers are the same as each other, because nobody can tell them apart.</summary>
    private static bool IsSame(string number, string other) => PhoneNumber.Same(PhoneNumber.Digits(number), PhoneNumber.Digits(other));

    // ---- Storage -----------------------------------------------------------

    private void Store<T>(string setting, IReadOnlyList<T> items)
    {
        _hub.SetSetting(setting, JsonSerializer.Serialize(items));
        Changed?.Invoke();
    }

    private List<T> Load<T>(string setting)
    {
        try
        {
            return JsonSerializer.Deserialize<List<T>>(_hub.GetSetting(setting) ?? "[]") ?? [];
        }
        catch (JsonException)
        {
            return []; // written by another version
        }
    }
}
