namespace EcoLink.Core;

/// <summary>
/// Names for calls that a phone could only report with a number, for example because EcoLink may not read the
/// contacts there. The contacts of the other phones are often the same.
/// </summary>
internal sealed class CallNames
{
    private readonly Dictionary<string, string> _names = [];

    /// <param name="books">The phone with the call comes first, because the same number can have several names.</param>
    public CallNames(IEnumerable<PhoneBookInfo?> books, IEnumerable<CallPerson> own)
    {
        foreach (var book in books)
        {
            foreach (var contact in book?.Contacts ?? [])
            {
                foreach (var number in contact.Numbers) Add(number, contact.Name);
            }
        }
        foreach (var person in own) Add(person.Number, person.Name);
        // Somebody who was called from a phone that knew the name.
        foreach (var call in books.SelectMany(b => b?.RecentCalls ?? [])) Add(call.Number, call.Name);
    }

    private void Add(string number, string name)
    {
        if (name.Length > 0 && PhoneNumber.Key(number) is { Length: > 0 } key) _names.TryAdd(key, name);
    }

    public string Of(string name, string number) =>
        name.Length > 0 ? name : _names.GetValueOrDefault(PhoneNumber.Key(number), "");

    public CallsInfo In(CallsInfo calls) => calls with
    {
        Calls = [.. calls.Calls.Select(c => c with
        {
            Name = Of(c.Name, c.Number),
            Members = [.. c.Members.Select(m => m with { Name = Of(m.Name, m.Number) })],
        })],
    };

    public PhoneBookInfo In(PhoneBookInfo book) => book.RecentCalls.All(c => c.Name.Length > 0) ? book
        : book with { RecentCalls = [.. book.RecentCalls.Select(c => c with { Name = Of(c.Name, c.Number) })] };
}
