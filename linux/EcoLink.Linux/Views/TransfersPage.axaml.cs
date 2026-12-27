using Avalonia.Controls;
using Avalonia.Interactivity;
using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux.Views;

public sealed partial class TransfersPage : PageView
{
    public TransfersPage()
    {
        InitializeComponent();
        List.ItemsSource = Hub.Transfers.Items;
    }

    protected override void Start() => Hub.Transfers.Items.CollectionChanged += OnChanged;
    protected override void Stop() => Hub.Transfers.Items.CollectionChanged -= OnChanged;
    protected override void Update() => Empty.IsVisible = Hub.Transfers.Items.Count == 0;
    private void OnChanged(object? sender, System.Collections.Specialized.NotifyCollectionChangedEventArgs e) => UpdateSoon();

    private static TransferItem ItemOf(object? sender) => (TransferItem)((Control)sender!).DataContext!;

    private void OnPause(object? sender, RoutedEventArgs e) => Hub.Transfers.Pause(ItemOf(sender));
    private void OnResume(object? sender, RoutedEventArgs e) => Hub.Transfers.Resume(ItemOf(sender));
    private void OnRetry(object? sender, RoutedEventArgs e) => Hub.Transfers.Retry(ItemOf(sender));
    private void OnCancel(object? sender, RoutedEventArgs e) => Hub.Transfers.Cancel(ItemOf(sender));
    private void OnOpenFile(object? sender, RoutedEventArgs e) => Desktop.OpenFile(ItemOf(sender).Path!);
    private void OnShow(object? sender, RoutedEventArgs e) => Desktop.ShowInFolder(ItemOf(sender).Path!);
    private void OnPauseAll(object? sender, RoutedEventArgs e) => Hub.Transfers.PauseAll();
    private void OnResumeAll(object? sender, RoutedEventArgs e) => Hub.Transfers.ResumeAll();
    private void OnClear(object? sender, RoutedEventArgs e) => Hub.Transfers.ClearFinished();
    private void OnOpenFolder(object? sender, RoutedEventArgs e) => Desktop.OpenFolder(Hub.DownloadFolder);
}
