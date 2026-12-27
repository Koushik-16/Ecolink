using System.Text;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;

namespace EcoLink.App.Views;

public sealed record ActivityItem(string Glyph, string Text, string Time)
{
    /// <summary>What a screen reader says.</summary>
    public override string ToString() => $"{Text}, {Time}";

    public static ActivityItem From(LogEntry entry)
    {
        var time = DateTimeOffset.FromUnixTimeMilliseconds(entry.AtMs).LocalDateTime;
        var (glyph, text) = entry.Kind switch
        {
            "paired" => ("\uE710", $"{entry.DeviceName} was paired"),
            "removed" => ("\uE74D", $"{entry.DeviceName} was removed"),
            "connected" => ("\uE839", $"{entry.DeviceName} connected"),
            "disconnected" => ("\uEB55", $"{entry.DeviceName} disconnected"),
            "sent" => ("\uE898", $"{entry.Detail} sent to {entry.DeviceName}"),
            "received" => ("\uE896", $"{entry.Detail} received from {entry.DeviceName}"),
            "synced" => ("\uE895", $"{entry.Detail} synced with {entry.DeviceName}"),
            "called" => ("\uEA8F", $"You called {entry.DeviceName}"),
            "command" => ("\uE756", $"{entry.DeviceName} started \"{entry.Detail}\""),
            "called_us" => ("\uEA8F", $"{entry.DeviceName} called this PC"),
            _ => ("\uE946", $"{entry.DeviceName} {entry.Kind}"),
        };
        return new(glyph, text, time.Date == DateTime.Today ? $"{time:T}" : $"{time:g}");
    }
}

public sealed partial class ActivityPage : Page
{
    private readonly DeviceHub _hub = App.Hub;
    private readonly ShownList<ActivityItem> _items = [];
    private bool _loading;
    private bool _again;

    public ActivityPage()
    {
        InitializeComponent();
        Entries.ItemsSource = _items;
        Loaded += (_, _) =>
        {
            _hub.LogChanged += Reload;
            _hub.DayChanged += Reload;
            Reload();
        };
        Unloaded += (_, _) =>
        {
            _hub.LogChanged -= Reload;
            _hub.DayChanged -= Reload;
        };
    }

    /// <summary>Many events can come at once, for example when a folder is synchronised.</summary>
    private async void Reload()
    {
        _again = true;
        if (_loading) return;
        _loading = true;
        List<ActivityItem> items = [];
        while (_again)
        {
            _again = false;
            items = await Task.Run(() => _hub.GetLog().Select(ActivityItem.From).ToList());
        }
        _loading = false;
        _items.Show(items);
        Empty.Visibility = items.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        Actions.Visibility = items.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
    }

    private void OnClear(object sender, RoutedEventArgs e)
    {
        ClearFlyout.Hide();
        _hub.ClearLog();
    }

    private async void OnExport(object sender, RoutedEventArgs e)
    {
        var picker = new FileSavePicker(XamlRoot.ContentIslandEnvironment.AppWindowId)
        {
            SuggestedFileName = $"EcoLink activity {DateTime.Now:yyyy-MM-dd}",
            FileTypeChoices = { { "CSV file (not encrypted)", [".csv"] } },
        };
        if (await picker.PickSaveFileAsync() is not { } file) return;
        try
        {
            // The byte order mark makes Excel read it as UTF-8.
            await File.WriteAllTextAsync(file.Path, await Task.Run(() => ActivityCsv.Create(_hub.GetLog(uint.MaxValue))), new UTF8Encoding(true));
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            await new ContentDialog
            {
                XamlRoot = XamlRoot,
                Title = "The file could not be saved",
                Content = error.Message,
                CloseButtonText = "Close",
            }.ShowAsync();
        }
    }
}
