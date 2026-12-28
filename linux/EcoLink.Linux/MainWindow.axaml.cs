using System.Collections.ObjectModel;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Media;
using CommunityToolkit.Mvvm.ComponentModel;
using EcoLink.Core;
using EcoLink.Linux.Views;

namespace EcoLink.Linux;

/// <param name="group">The page is hidden while this feature is turned off.</param>
public sealed partial class PageItem(string id, string title, string icon, string group = "") : ObservableObject
{
    public string Id { get; } = id;
    public string Title { get; } = title;
    public Geometry? Icon { get; } = Ui.Shape(icon);
    public string Group { get; } = group;

    [ObservableProperty]
    public partial string Badge { get; set; } = "";
}

public sealed partial class MainWindow : Window
{
    private const double CompactBelow = 760;

    private static readonly PageItem[] All =
    [
        new("devices", "Devices", "Phone"), new("calls", "Phone", "Call", "calls"), new("messages", "Messages", "Chat", "sms"),
        new("files", "Files", "Folder", "browse"), new("transfers", "Transfers", "Transfers", "files"),
        new("notifications", "Notifications", "Bell", "notifications"), new("clipboard", "Clipboard", "Clipboard", "clipboard"),
        new("history", "History", "History"), new("settings", "Settings", "Settings"),
    ];

    private readonly ObservableCollection<PageItem> _shown = [];
    private readonly Dictionary<string, PageView> _pages = [];
    private bool _navigating;

    public MainWindow()
    {
        InitializeComponent();
        Navigation.ItemsSource = _shown;
        SizeChanged += (_, _) => Navigation.Width = Bounds.Width < CompactBelow ? 60 : 200;
        KeyDown += (_, e) =>
        {
            if (e.Key == Key.Escape && Cover.IsVisible) CloseDialog();
        };
    }

    /// <summary>EcoLink goes on in the background; it is ended in the settings or with the icon in the panel.</summary>
    protected override void OnClosing(WindowClosingEventArgs e)
    {
        if (e.CloseReason is WindowCloseReason.WindowClosing && Main.IsVisible)
        {
            e.Cancel = true;
            Hide();
        }
        base.OnClosing(e);
        if (!Main.IsVisible && !e.Cancel) App.Quit();
    }

    public void ShowAndActivate()
    {
        Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
    }

    public void ShowApp()
    {
        Startup.IsVisible = false;
        Main.IsVisible = true;
        ShowPages();
        App.Hub.UsesChanged += _ => ShowPages();
        App.Hub.Messages.Changed += () => All.First(p => p.Id == "messages").Badge = App.Hub.Messages.Unread is > 0 and var unread ? $"{unread}" : "";
        Open("devices");
    }

    private void ShowPages()
    {
        var wanted = All.Where(p => p.Group.Length == 0 || App.Hub.Uses(p.Group)).ToList();
        foreach (var gone in _shown.Except(wanted).ToList()) _shown.Remove(gone);
        for (var i = 0; i < wanted.Count; i++)
        {
            if (i >= _shown.Count || _shown[i] != wanted[i]) _shown.Insert(i, wanted[i]);
        }
    }

    // ---- Pages -------------------------------------------------------------

    public string CurrentPage { get; private set; } = "";

    /// <summary>Also brings the window to the front, because a notification may have asked for the page.</summary>
    /// <param name="target">For example the device to show.</param>
    public void Open(string page, object? target = null)
    {
        if (!IsVisible && target is null && page == "devices" && App.StartsHidden) App.StartsHidden = false;
        else if (!IsActive) ShowAndActivate();
        CloseDialog();
        if (!_pages.TryGetValue(page, out var view))
        {
            _pages[page] = view = page switch
            {
                "device" => new DevicePage(),
                "calls" => new CallsPage(),
                "messages" => new MessagesPage(),
                "files" => new FilesPage(),
                "transfers" => new TransfersPage(),
                "notifications" => new NotificationsPage(),
                "clipboard" => new ClipboardPage(),
                "history" => new HistoryPage(),
                "settings" => new SettingsPage(),
                _ => new DevicesPage(),
            };
        }
        CurrentPage = page;
        view.Open(target);
        PagePlace.Content = view;
        _navigating = true;
        Navigation.SelectedItem = _shown.FirstOrDefault(p => p.Id == (page == "device" ? "devices" : page));
        _navigating = false;
    }

    public void OpenDevice(Device device) => Open("device", device);

    private void OnNavigated(object? sender, SelectionChangedEventArgs e)
    {
        if (!_navigating && Navigation.SelectedItem is PageItem page) Open(page.Id);
    }

    public void ShowWatchers(string text) => (WatchedText.Text, Watched.IsVisible) = (text, text.Length > 0);

    private void OnStopWatchers(object? sender, RoutedEventArgs e) => App.Live.StopWatchers();

    // ---- Dialogs -----------------------------------------------------------

    private Action? _closed;

    /// <param name="buttons">Each closes the dialog, unless it returns true.</param>
    public void ShowDialog(string title, Control content, Action? closed = null, params (string Title, Func<bool>? Run)[] buttons)
    {
        CloseDialog();
        _closed = closed;
        DialogTitle.Text = title;
        DialogContent.Content = content;
        DialogButtons.Children.Clear();
        foreach (var (index, (text, run)) in buttons.Index())
        {
            DialogButtons.Children.Add(Ui.Button(text, () =>
            {
                if (run?.Invoke() != true) CloseDialog();
            }, accent: index == 0 && buttons.Length > 1));
        }
        Cover.IsVisible = true;
        DialogButtons.Children.LastOrDefault()?.Focus();
    }

    public void CloseDialog()
    {
        if (!Cover.IsVisible) return;
        Cover.IsVisible = false;
        DialogContent.Content = null;
        var closed = _closed;
        _closed = null;
        closed?.Invoke();
    }

    public void Ask(string title, string text, string action, Action run) => ShowDialog(title, Ui.Text(text), null, (action, () =>
    {
        run();
        return false;
    }), ("Cancel", null));

    /// <summary>Files from the file manager: asks which device gets them.</summary>
    public void SendFiles(string[] files)
    {
        ShowAndActivate();
        if (App.Hub.Devices.Count == 0)
        {
            ShowDialog("No device yet", Ui.Text("Pair a device first. Then you can send files to it."), null, ("Close", null));
            return;
        }
        var list = new StackPanel { Spacing = 8 };
        list.Children.Add(Ui.Text(files.Length == 1 ? Path.GetFileName(files[0]) : $"{files.Length} files", "secondary"));
        foreach (var device in App.Hub.Devices.OrderByDescending(d => d.IsConnected))
        {
            var button = Ui.Button($"{device.Label} · {device.StatusText}", async () =>
            {
                CloseDialog();
                if (await App.Hub.Transfers.SendAsync(device, files) > 0) Open("transfers");
            });
            button.HorizontalAlignment = Avalonia.Layout.HorizontalAlignment.Stretch;
            list.Children.Add(button);
        }
        ShowDialog("Send to", list, null, ("Cancel", null));
    }

    // ---- Problems at the start ---------------------------------------------

    public void ShowStartupError(string message, bool canStartFresh)
    {
        ShowAndActivate();
        StartupBar.IsVisible = false;
        StartupText.Text = $"EcoLink could not start. {message}";
        FreshButton.IsVisible = canStartFresh;
    }

    /// <summary>The old data is kept in a folder beside the new one.</summary>
    private void OnStartFresh(object? sender, RoutedEventArgs e)
    {
        try
        {
            DatabaseKey.MoveToBackup(App.DataDirectory);
        }
        catch (Exception problem) when (problem is IOException or UnauthorizedAccessException)
        {
            StartupText.Text = $"The old data could not be moved. {problem.Message}";
            return;
        }
        Program.Copy.Dispose();
        Services.Tools.Start(Environment.ProcessPath!, [])?.Dispose();
        App.Quit();
    }
}
