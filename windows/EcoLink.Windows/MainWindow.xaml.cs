using CommunityToolkit.Mvvm.Input;
using EcoLink.Core;
using EcoLink.App.Services;
using EcoLink.App.Views;
using H.NotifyIcon;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Graphics;

namespace EcoLink.App;

public sealed partial class MainWindow : Window
{
    private readonly TaskbarIcon _tray;
    private bool _closing;
    private Hotkey? _hotkey;

    public MainWindow()
    {
        InitializeComponent();
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        var iconPath = Path.Combine(AppContext.BaseDirectory, "Assets", "EcoLink.ico");
        AppWindow.SetIcon(iconPath);
        var scale = GetDpiForWindow(WinRT.Interop.WindowNative.GetWindowHandle(this)) / 96.0;
        var size = new SizeInt32((int)(1120 * scale), (int)(760 * scale));
        if (WindowPlace.Load() is { } place) AppWindow.MoveAndResize(place);
        else AppWindow.Resize(size);
        if (AppWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.PreferredMinimumWidth = (int)(480 * scale);
            presenter.PreferredMinimumHeight = (int)(480 * scale);
        }
        // In a narrow window the menu button is above the page instead of beside it.
        Navigation.DisplayModeChanged += (_, e) => Pages.Margin = new Thickness(0, e.DisplayMode == NavigationViewDisplayMode.Minimal ? 20 : 0, 0, 0);
        AppWindow.Closing += (_, e) =>
        {
            if (_closing) return;
            // Closing the window keeps devices connected; "Quit" in the tray menu ends the app.
            e.Cancel = true;
            WindowPlace.Save(AppWindow);
            AppWindow.Hide();
        };

        var show = new RelayCommand(ShowAndActivate);
        _tray = new TaskbarIcon
        {
            ToolTipText = "EcoLink",
            Icon = new System.Drawing.Icon(iconPath, 32, 32),
            NoLeftClickDelay = true,
            LeftClickCommand = show,
            ContextMenuMode = ContextMenuMode.PopupMenu,
            ContextFlyout = new MenuFlyout
            {
                Items =
                {
                    new MenuFlyoutItem { Text = "Open EcoLink", Command = show },
                    new MenuFlyoutSeparator(),
                    new MenuFlyoutItem { Text = "Quit", Command = new RelayCommand(App.Quit) },
                },
            },
        };
        _tray.ForceCreate();
    }

    public void ShowAndActivate()
    {
        AppWindow.Show();
        if (AppWindow.Presenter is OverlappedPresenter { State: OverlappedPresenterState.Minimized } presenter)
        {
            presenter.Restore();
        }
        Activate();
        SetForegroundWindow(WinRT.Interop.WindowNative.GetWindowHandle(this));
    }

    public void ShowApp()
    {
        Loading.IsActive = false;
        Navigation.Visibility = Visibility.Visible;
        Navigation.SelectedItem = Navigation.MenuItems[0];
        ShowPages();
        App.Hub.UsesChanged += _ => ShowPages();
        var notifications = App.Hub.Notifications.Items;
        notifications.CollectionChanged += (_, _) =>
        {
            NotificationsBadge.Value = Math.Min(notifications.Count, 99);
            NotificationsBadge.Visibility = notifications.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        };
        App.Hub.Messages.Changed += () =>
        {
            MessagesBadge.Value = Math.Min(App.Hub.Messages.Unread, 99);
            MessagesBadge.Visibility = MessagesBadge.Value > 0 ? Visibility.Visible : Visibility.Collapsed;
        };
        App.Hub.Devices.CollectionChanged += (_, e) =>
        {
            foreach (Core.Device device in e.OldItems ?? Array.Empty<Core.Device>()) device.PropertyChanged -= OnDeviceChanged;
            foreach (Core.Device device in e.NewItems ?? Array.Empty<Core.Device>()) device.PropertyChanged += OnDeviceChanged;
            QueueTray();
        };
        foreach (var device in App.Hub.Devices) device.PropertyChanged += OnDeviceChanged;
        App.Live.Changed += ShowWatchers;
        App.Hub.PermissionWanted += (device, permission) =>
        {
            _questions.Add((device, permission));
            ShowQuestion();
        };
        App.Hub.PermissionAnswered += Forget;
        App.Hub.PermissionChanged += Forget;
        UpdateTray();
        _hotkey = new Hotkey(WinRT.Interop.WindowNative.GetWindowHandle(this), () => Open("clipboard"));
    }

    /// <summary>A page of a feature that is turned off would always be empty.</summary>
    private void ShowPages()
    {
        foreach (var item in Navigation.MenuItems.OfType<NavigationViewItem>())
        {
            var group = item.Tag switch
            {
                "calls" => "calls", "messages" => "sms", "photos" or "files" => "browse", "transfers" => "files",
                "notifications" => "notifications", "clipboard" => "clipboard", _ => "",
            };
            item.Visibility = DevicesPage.If(group.Length == 0 || App.Hub.Uses(group));
        }
    }

    private readonly List<(Device Device, DevicePermission Permission)> _questions = [];

    /// <summary>Windows can hold back notifications, for example with "Do not disturb". So each question is here too.</summary>
    private void ShowQuestion()
    {
        Question.IsOpen = _questions.Count > 0;
        if (_questions.Count == 0) return;
        var (device, permission) = _questions[0];
        (Question.Title, Question.Message) = DeviceHub.QuestionOf(device, permission);
        OnceButton.Visibility = DevicesPage.If(permission is DevicePermission.Camera or DevicePermission.Microphone);
    }

    private void Forget(Device device, DevicePermission permission)
    {
        if (_questions.RemoveAll(q => q == (device, permission) || !App.Hub.Devices.Contains(q.Device)) > 0) ShowQuestion();
    }

    private void OnAnswer(object sender, RoutedEventArgs e)
    {
        if (_questions.Count == 0) return;
        App.Hub.Answer(_questions[0].Device, _questions[0].Permission, Enum.Parse<PermissionAnswer>((string)((Button)sender).Tag));
    }

    /// <summary>The user always sees who uses the camera or the microphone of this PC, also in the tray.</summary>
    private void ShowWatchers()
    {
        var text = App.Live.Watchers;
        (Watched.Message, Watched.IsOpen) = (text, text.Length > 0);
        _tray.ToolTipText = text.Length > 0 ? $"EcoLink – {(text.Length > 100 ? text[..100] : text)}" : "EcoLink";
    }

    private void OnStopWatchers(object sender, RoutedEventArgs e) => App.Live.StopWatchers();

    private int _trayDevices;
    private bool _trayQueued;

    private void OnDeviceChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(Core.Device.IsConnected) or nameof(Core.Device.Features) or nameof(Core.Device.Label)) QueueTray();
    }

    /// <summary>Many devices can come back at the same moment, for example after standby. The menu is built once then.</summary>
    private void QueueTray()
    {
        if (_trayQueued) return;
        _trayQueued = DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            _trayQueued = false;
            UpdateTray();
        });
    }

    /// <summary>The connected devices with what is needed most often, above the other entries.</summary>
    private void UpdateTray()
    {
        var menu = ((MenuFlyout)_tray.ContextFlyout).Items;
        for (; _trayDevices > 0; _trayDevices--) menu.RemoveAt(0);
        var connected = App.Hub.Devices.Where(d => d.IsConnected).ToList();
        if (connected.Count == 0) return;
        foreach (var device in connected)
        {
            var actions = new MenuFlyoutSubItem { Text = device.Label };
            void Add(bool possible, string text, Action action)
            {
                if (possible) actions.Items.Add(new MenuFlyoutItem { Text = text, Command = new RelayCommand(action) });
            }
            Add(true, "Open", () => OpenDevice(device));
            Add(device.CanMirror, "Mirror screen", () => StreamWindow.Request(device, Core.StreamKind.Screen));
            Add(device.CanBrowse, "Show files", () => BrowseFiles(device));
            Add(device.CanTakePhotos, "Take a photo", () => App.Hub.TakePhoto(device));
            Add(true, "Ring", () => _ = App.Hub.WakeAsync(device));
            Add(true, "Disconnect", () => App.Hub.SetPaused(device, true));
            menu.Insert(_trayDevices++, actions);
        }
        menu.Insert(_trayDevices++, new MenuFlyoutSeparator());
    }

    /// <summary>Shows the window with a page, by its tag.</summary>
    public void Open(string page, object? parameter = null)
    {
        var item = Navigation.MenuItems.OfType<NavigationViewItem>().First(i => (string)i.Tag == page);
        _parameter = parameter;
        // Selecting it again does nothing, although a page of a single device may be open.
        if (ReferenceEquals(Navigation.SelectedItem, item)) ShowPage(item);
        else Navigation.SelectedItem = item;
        ShowAndActivate();
    }

    /// <summary>Shows a page that belongs to an item of the menu, without building the item's own page first.</summary>
    private void Open(string item, Type page, object parameter)
    {
        _selecting = true;
        Navigation.SelectedItem = Navigation.MenuItems.OfType<NavigationViewItem>().First(i => (string)i.Tag == item);
        _selecting = false;
        Pages.Navigate(page, parameter);
        Pages.BackStack.Clear();
        ShowAndActivate();
    }

    private bool _selecting;

    /// <summary>Shows everything one device can do.</summary>
    public void OpenDevice(Core.Device device)
    {
        Open("devices", typeof(DevicePage), device);
    }

    public void BrowseFiles(Core.Device device, FolderStep? folder = null)
    {
        Open("files", typeof(FilesPage), new FolderTarget(device, folder));
    }

    /// <summary>Asks for the device. Files for one that is away are sent when it comes back.</summary>
    public async void SendFiles(string[] files)
    {
        ShowAndActivate();
        var devices = App.Hub.Devices.OrderByDescending(d => d.IsConnected).ToList();
        var list = new ListView
        {
            ItemsSource = devices, ItemTemplate = (DataTemplate)Application.Current.Resources["DeviceAndStatus"],
            SelectedIndex = devices.Count > 0 ? 0 : -1, MinWidth = 280,
        };
        var dialog = new ContentDialog
        {
            XamlRoot = Content.XamlRoot,
            Title = files.Length == 1 ? $"Send {Path.GetFileName(files[0])}" : $"Send {files.Length} files",
            Content = devices.Count > 0 ? list : new TextBlock { Text = "Add a device first." },
            PrimaryButtonText = devices.Count > 0 ? "Send" : "",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
        };
        try
        {
            if (await dialog.ShowAsync() != ContentDialogResult.Primary || list.SelectedItem is not Core.Device device) return;
            if (await App.Hub.Transfers.SendAsync(device, files) > 0) Open("transfers");
        }
        catch (System.Runtime.InteropServices.COMException)
        {
            // Another question is open. Only one can be shown at a time.
        }
    }

    /// <summary>Opens the conversation with a number, or a new one.</summary>
    public void WriteTo(Core.Device phone, Core.PhoneNumber number)
    {
        Open("messages", new MessageTarget(phone, number));
    }

    // ---- Back --------------------------------------------------------------

    /// <summary>The pages of a single device lead back to the page they belong to.</summary>
    private string? PageBefore => Pages.Content switch
    {
        DevicePage => "devices",
        FilesPage => "files",
        _ => null,
    };

    private void OnNavigated(object sender, Microsoft.UI.Xaml.Navigation.NavigationEventArgs e) => AppTitleBar.IsBackButtonVisible = PageBefore is not null;

    private void GoBack()
    {
        if (Pages.Content is FilesPage files && files.GoUp()) return;
        if (PageBefore is { } page) Open(page);
    }

    private void OnBackRequested(TitleBar sender, object args) => GoBack();

    private void OnBackKey(Microsoft.UI.Xaml.Input.KeyboardAccelerator sender, Microsoft.UI.Xaml.Input.KeyboardAcceleratorInvokedEventArgs args)
    {
        args.Handled = true;
        GoBack();
    }

    /// <summary>The back button of a mouse.</summary>
    private void OnPointerPressed(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
    {
        if (!e.GetCurrentPoint(null).Properties.IsXButton1Pressed) return;
        e.Handled = true;
        GoBack();
    }

    private object? _parameter;

    /// <summary>Leads back from the pages of a single device, which have no item of their own.</summary>
    private void OnItemInvoked(NavigationView sender, NavigationViewItemInvokedEventArgs args)
    {
        if (Pages.Content is FilesPage && (args.InvokedItemContainer as NavigationViewItem)?.Tag is "files") Pages.Navigate(typeof(FoldersPage));
        if (Pages.Content is DevicePage && (args.InvokedItemContainer as NavigationViewItem)?.Tag is "devices") Pages.Navigate(typeof(DevicesPage));
    }

    /// <param name="canStartFresh">Only if the saved data itself is the problem.</param>
    public void ShowStartupError(string message, bool canStartFresh)
    {
        StartFreshButton.Visibility = StartFreshText.Visibility = canStartFresh ? Visibility.Visible : Visibility.Collapsed;
        Loading.IsActive = false;
        StartupErrorText.Text = message;
        StartupError.Visibility = Visibility.Visible;
        ShowAndActivate();
    }

    public void CloseForGood()
    {
        _closing = true;
        if (AppWindow.IsVisible) WindowPlace.Save(AppWindow);
        _hotkey?.Dispose();
        _tray.Dispose();
        Close();
    }

    private void OnNavigate(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (!_selecting) ShowPage(args.IsSettingsSelected ? null : args.SelectedItem as NavigationViewItem);
    }

    /// <summary>Without an item: the settings.</summary>
    private void ShowPage(NavigationViewItem? item)
    {
        var page = item is null
            ? typeof(SettingsPage)
            : item.Tag switch
            {
                "activity" => typeof(ActivityPage),
                "transfers" => typeof(TransfersPage),
                "notifications" => typeof(NotificationsPage),
                "clipboard" => typeof(ClipboardPage),
                "calls" => typeof(CallsPage),
                "messages" => typeof(MessagesPage),
                "photos" => typeof(PhotosPage),
                "files" => typeof(FoldersPage),
                _ => typeof(DevicesPage),
            };
        Pages.Navigate(page, _parameter);
        _parameter = null;
        Pages.BackStack.Clear();
    }

    private void OnStartFresh(object sender, RoutedEventArgs e)
    {
        try
        {
            Core.DatabaseKey.MoveToBackup(App.DataDirectory);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            StartupErrorText.Text = error.Message;
            return;
        }
        Microsoft.Windows.AppLifecycle.AppInstance.Restart("");
    }

    private void OnQuit(object sender, RoutedEventArgs e) => App.Quit();

    /// <summary>Leaves the window out of screenshots, recordings and shared screens.</summary>
    public void HideFromRecordings(bool hide) => SetWindowDisplayAffinity(WinRT.Interop.WindowNative.GetWindowHandle(this), hide ? ExcludeFromCapture : 0);

    private const uint ExcludeFromCapture = 0x11;

    [System.Runtime.InteropServices.LibraryImport("user32.dll")]
    [return: System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.Bool)]
    private static partial bool SetWindowDisplayAffinity(nint window, uint affinity);

    [System.Runtime.InteropServices.LibraryImport("user32.dll")]
    private static partial uint GetDpiForWindow(nint window);

    [System.Runtime.InteropServices.LibraryImport("user32.dll")]
    [return: System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.Bool)]
    private static partial bool SetForegroundWindow(nint window);
}
