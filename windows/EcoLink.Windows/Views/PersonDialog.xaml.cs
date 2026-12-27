using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.ApplicationModel.DataTransfer;

namespace EcoLink.App.Views;

/// <summary>One person: all calls with them, and what the user keeps about them. Saves when it closes.</summary>
public sealed partial class PersonDialog : ContentDialog
{
    private const string NoKey = "None";
    private readonly Device _phone;
    private readonly PhoneNumber _number;
    private readonly CallPerson _before;
    /// <summary>If the phone lets this PC change its favorites.</summary>
    private readonly ContactInfo? _contact;
    private readonly bool _isBlocked;

    public PersonDialog(Device phone, PhoneNumber number)
    {
        (_phone, _number) = (phone, number);
        InitializeComponent();
        var hidden = number.Number.Length == 0;
        Title = number.Name.Length > 0 ? number.Name : hidden ? "Hidden number" : number.Number;
        NumberText.Text = number.Name.Length > 0 ? number.Number : "Not in the contacts";
        CallButton.IsEnabled = CopyButton.IsEnabled = RemindButton.IsEnabled = !hidden;
        WriteButton.Visibility = DevicesPage.If(phone.CanText && !hidden);
        Own.Visibility = DevicesPage.If(!hidden);

        _before = App.Hub.CallBook.Get(number.Number, number.Name);
        var book = phone.PhoneBook;
        if (book is { CanEdit: true } && CallBook.ContactOf(book, number.Number) is { Id.Length: > 0 } contact) _contact = contact;
        Favorite.IsOn = _before.IsFavorite || CallBook.ContactOf(book, number.Number) is { Starred: true };
        _isBlocked = CallBook.IsBlocked(book, number.Number);
        BlockButton.Content = _isBlocked ? "Unblock number" : "Block number";
        BlockButton.Visibility = DevicesPage.If(book is { CanBlock: true } && !hidden);
        DeleteButton.Visibility = DevicesPage.If(book is { CanEdit: true } && !hidden && CallBook.With(book, number.Number).Count > 0);
        Note.Text = _before.Note;
        KeyBox.ItemsSource = CallBook.Keys.Select(TextOf).Prepend(NoKey).ToList();
        KeyBox.SelectedIndex = _before.Key.Length == 0 ? 0 : CallBook.Keys.ToList().IndexOf(_before.Key) + 1;
        foreach (var (text, at) in Times(DateTime.Now))
        {
            var item = new MenuFlyoutItem { Text = text };
            item.Click += (_, _) =>
            {
                App.Hub.CallBook.Remind(phone.Id, number.Number, number.Name, at);
                ShowReminder();
            };
            RemindMenu.Items.Add(item);
        }
        ShowReminder();

        var calls = CallBook.With(phone.PhoneBook, number.Number);
        var seconds = calls.Sum(c => (long)c.DurationS);
        Summary.Text = calls.Count == 0 ? "No calls in the phone's recent history"
            : $"{(calls.Count == 1 ? "1 call" : $"{calls.Count} calls")}, {RecentCard.TimeOf(seconds)} in total";
        History.ItemsSource = calls.Select(c => new RecentCard(c)).ToList();
        Closing += (_, _) => Save();
    }

    private string TextOf(string key) =>
        App.Hub.CallBook.ForKey(key) is { } other && other.Number != _before.Number
            ? $"{key} (now {(other.Name.Length > 0 ? other.Name : other.Number)})"
            : key;

    /// <summary>What still makes sense at this time of the day.</summary>
    internal static IEnumerable<(string Text, DateTimeOffset At)> Times(DateTime now)
    {
        yield return ("In 10 minutes", now.AddMinutes(10));
        yield return ("In 1 hour", now.AddHours(1));
        if (now.Hour < 17) yield return ("This evening, 18:00", now.Date.AddHours(18));
        yield return ("Tomorrow, 9:00", now.Date.AddDays(1).AddHours(9));
    }

    private void ShowReminder()
    {
        var digits = PhoneNumber.Digits(_number.Number);
        var reminder = App.Hub.CallBook.Reminders.FirstOrDefault(r => PhoneNumber.Same(PhoneNumber.Digits(r.Number), digits));
        ReminderText.Text = reminder is null ? "" : $"EcoLink reminds you on {reminder.At.LocalDateTime:g}. It must be running then.";
        ReminderText.Visibility = DevicesPage.If(reminder is not null);
    }

    private void Save()
    {
        var after = _before with
        {
            // The favorites of the phone are kept there.
            IsFavorite = _contact is null && Favorite.IsOn,
            Key = KeyBox.SelectedIndex > 0 ? CallBook.Keys[KeyBox.SelectedIndex - 1] : "",
            Note = Note.Text.Trim(),
        };
        if (after != _before) App.Hub.CallBook.Save(after);
        if (_contact is { } contact && contact.Starred != Favorite.IsOn) App.Hub.Call(_phone, Favorite.IsOn ? "star" : "unstar", value: contact.Id);
    }

    private void OnBlock(object sender, RoutedEventArgs e)
    {
        Hide();
        App.Hub.Call(_phone, _isBlocked ? "unblock" : "block", value: _number.Number);
    }

    private void OnDelete(object sender, RoutedEventArgs e)
    {
        DeleteFlyout.Hide();
        Hide();
        App.Hub.Call(_phone, "delete_calls_with", value: _number.Number);
    }

    private void OnCall(object sender, RoutedEventArgs e)
    {
        Hide();
        CallsPage.Dial(_phone, _number.Number);
    }

    private void OnWrite(object sender, RoutedEventArgs e)
    {
        Hide();
        App.Window.WriteTo(_phone, _number);
    }

    private void OnCopy(object sender, RoutedEventArgs e)
    {
        var data = new DataPackage();
        data.SetText(_number.Number);
        Clipboard.SetContent(data);
    }
}
