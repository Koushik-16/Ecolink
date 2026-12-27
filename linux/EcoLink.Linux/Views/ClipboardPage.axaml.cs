using Avalonia.Controls;
using Avalonia.Interactivity;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

public sealed partial class ClipboardPage : PageView
{
    public ClipboardPage()
    {
        InitializeComponent();
        List.ItemsSource = Hub.Clipboard.History;
    }

    protected override void Start()
    {
        Hub.Clipboard.History.CollectionChanged += OnChanged;
        (Sends.IsChecked, Receives.IsChecked) = (Hub.Clipboard.Sends, Hub.Clipboard.Receives);
    }

    protected override void Stop() => Hub.Clipboard.History.CollectionChanged -= OnChanged;
    protected override void Update() => Empty.IsVisible = Hub.Clipboard.History.Count == 0;
    private void OnChanged(object? sender, System.Collections.Specialized.NotifyCollectionChangedEventArgs e) => UpdateSoon();

    private static ClipEntry EntryOf(object? sender) => (ClipEntry)((Control)sender!).DataContext!;

    private void OnSends(object? sender, RoutedEventArgs e) => Hub.Clipboard.Sends = Sends.IsChecked == true;
    private void OnReceives(object? sender, RoutedEventArgs e) => Hub.Clipboard.Receives = Receives.IsChecked == true;
    private void OnClear(object? sender, RoutedEventArgs e) => Hub.Clipboard.Clear();
    private void OnRemove(object? sender, RoutedEventArgs e) => Hub.Clipboard.Remove(EntryOf(sender));

    private async void OnCopy(object? sender, RoutedEventArgs e)
    {
        var entry = EntryOf(sender);
        if (App.Clipboard is { } clipboard) await clipboard.SetAsync(new ClipboardItem(entry.Text, entry.Html, entry.Image, false));
    }
}
