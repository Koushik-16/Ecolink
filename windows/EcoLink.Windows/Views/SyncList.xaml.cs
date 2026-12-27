using System.Collections.Specialized;
using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace EcoLink.App.Views;

/// <summary>The synced folders of one device, or of all.</summary>
public sealed partial class SyncList : UserControl
{
    private readonly FolderSync _sync = App.Hub.Sync;

    public SyncList()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            _sync.Folders.CollectionChanged += OnChanged;
            Update();
        };
        Unloaded += (_, _) => _sync.Folders.CollectionChanged -= OnChanged;
    }

    /// <summary>Set it before the control is shown. Without it, all folders are listed.</summary>
    public Device? Device { get; set; }

    public static Visibility Not(bool value) => value ? Visibility.Collapsed : Visibility.Visible;

    private void OnChanged(object? sender, NotifyCollectionChangedEventArgs e) => Update();

    private void Update()
    {
        var folders = _sync.Folders.Where(f => Device is null || f.DeviceId == Device.Id).ToList();
        List.ItemsSource = folders;
        Empty.Visibility = Not(folders.Count > 0);
    }

    private static SyncedFolder FolderOf(object sender) => (SyncedFolder)((FrameworkElement)sender).Tag;

    private async void OnAdd(object sender, RoutedEventArgs e) => await new SyncDialog(Device) { XamlRoot = XamlRoot }.ShowAsync();
    private void OnCheck(object sender, RoutedEventArgs e) => _sync.CheckNow(FolderOf(sender));

    private void OnOpen(object sender, RoutedEventArgs e)
    {
        var path = FolderOf(sender).LocalPath;
        if (Directory.Exists(path)) FileActions.OpenFolder(path);
    }

    private async void OnRemove(object sender, RoutedEventArgs e)
    {
        var folder = FolderOf(sender);
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = $"Stop syncing {folder.Name}?",
            Content = "All files stay where they are.",
            PrimaryButtonText = "Stop syncing",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
        };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary) _sync.Remove(folder);
    }
}
