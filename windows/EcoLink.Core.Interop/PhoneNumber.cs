using System.Globalization;
using System.Text;

namespace EcoLink.Core;

/// <param name="Kind">For example "Mobile", or empty.</param>
public sealed record PhoneNumber(string Name, string Number, string Kind = "")
{
    /// <summary>Enough to tell numbers apart, with or without a country code.</summary>
    private const int LocalDigits = 8;

    public string Detail => Kind.Length > 0 ? $"{Kind} · {Number}" : Number;
    public string Label => $"{Name}  {Number}";
    public string Initial => Name.Length > 0 ? Name[..1].ToUpperInvariant() : "#";
    public override string ToString() => Number;

    public static string Digits(string text) => string.Concat(text.Where(c => char.IsAsciiDigit(c) || c is '*' or '#'));

    /// <summary>A name alone cannot be called.</summary>
    public static bool IsNumber(string text) => Digits(text).Length > 0 && !text.Any(char.IsLetter);

    public static bool Same(string digits, string other) => digits == other
        || (digits.Length >= LocalDigits && other.Length >= LocalDigits && digits[^LocalDigits..] == other[^LocalDigits..]);

    /// <summary>The same for all ways to write a number, with or without a country code. Empty for hidden numbers.</summary>
    internal static string Key(string number) => Digits(number) is { Length: > LocalDigits } digits ? digits[^LocalDigits..] : Digits(number);

    /// <summary>All numbers of the contacts that match, by name or digits.</summary>
    public static IEnumerable<PhoneNumber> Find(PhoneBookInfo? book, string search) => (book?.Contacts ?? [])
        .SelectMany(c => c.Numbers.Select((n, i) => new PhoneNumber(c.Name, n, c.Labels.ElementAtOrDefault(i) ?? "")))
        .Where(n => n.Matches(search));

    /// <summary>By a part of the name or number, or by the keys that have the letters of the name.</summary>
    public bool Matches(string search)
    {
        search = search.Trim();
        if (search.Length == 0 || Name.Contains(search, StringComparison.CurrentCultureIgnoreCase)) return true;
        if (!IsNumber(search)) return false;
        var digits = Digits(search);
        return Digits(Number).Contains(digits) || IsTypedWith(digits);
    }

    private const string KeyOfLetter = "22233344455566677778889999"; // A to Z

    /// <summary>For example 5646 for "John", 7648 for "Anna Smith" and 27 for its initials.</summary>
    private bool IsTypedWith(string digits)
    {
        var words = Name.Normalize(NormalizationForm.FormD)
            .Where(c => CharUnicodeInfo.GetUnicodeCategory(c) != UnicodeCategory.NonSpacingMark)
            .Aggregate(new StringBuilder(), (text, c) => text.Append(
                char.IsAsciiLetter(c) ? KeyOfLetter[char.ToUpperInvariant(c) - 'A'] : char.IsAsciiDigit(c) ? c : ' '))
            .ToString().Split(' ', StringSplitOptions.RemoveEmptyEntries);
        return Enumerable.Range(0, words.Length).Any(i => string.Concat(words[i..]).StartsWith(digits, StringComparison.Ordinal))
            || string.Concat(words.Select(w => w[0])).StartsWith(digits, StringComparison.Ordinal);
    }
}
