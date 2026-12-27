using Avalonia.Controls;
using Avalonia.Interactivity;
using Avalonia.VisualTree;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

public sealed partial class NotificationsPage : PageView
{
    public NotificationsPage()
    {
        InitializeComponent();
        List.ItemsSource = Hub.Notifications.Items;
    }

    protected override void Start()
    {
        Hub.Notifications.Items.CollectionChanged += OnChanged;
        Quiet.IsChecked = Hub.Notifications.IsQuiet;
    }

    protected override void Stop() => Hub.Notifications.Items.CollectionChanged -= OnChanged;
    protected override void Update() => Empty.IsVisible = Hub.Notifications.Items.Count == 0;
    private void OnChanged(object? sender, System.Collections.Specialized.NotifyCollectionChangedEventArgs e) => UpdateSoon();

    private static NotificationItem ItemOf(object? sender) =>
        ((Control)sender!).GetVisualAncestors().OfType<ListBoxItem>().First().DataContext as NotificationItem ?? throw new InvalidOperationException();

    private void OnButton(object? sender, RoutedEventArgs e)
    {
        var item = ItemOf(sender);
        var button = (NotificationButton)((Control)sender!).DataContext!;
        var index = (uint)Array.IndexOf(item.Info.Buttons, button);
        if (!button.AcceptsText)
        {
            Hub.Notifications.Press(item, index);
            return;
        }
        var box = new TextBox { AcceptsReturn = true, MaxHeight = 160, TextWrapping = Avalonia.Media.TextWrapping.Wrap };
        App.Window.ShowDialog($"{button.Title}: {item.Info.Title}", box, null, ("Send", () =>
        {
            if (box.Text is { Length: > 0 } text) Hub.Notifications.Press(item, index, text);
            return false;
        }), ("Cancel", null));
        box.Focus();
    }

    private void OnMute(object? sender, RoutedEventArgs e)
    {
        var info = ItemOf(sender).Info;
        var muted = Hub.Notifications.IsMuted(info.AppId);
        App.Window.Ask(muted ? $"Show pop-ups of {info.AppName} again?" : $"No pop-ups of {info.AppName}?",
            "Its notifications stay in this list either way.", muted ? "Show them" : "Mute", () => Hub.Notifications.SetMuted(info.AppId, !muted));
    }

    private void OnDismiss(object? sender, RoutedEventArgs e) => Hub.Notifications.Dismiss(ItemOf(sender));
    private void OnDismissAll(object? sender, RoutedEventArgs e) => Hub.Notifications.DismissAll(Hub.Notifications.Items);
    private void OnQuiet(object? sender, RoutedEventArgs e) => Hub.Notifications.IsQuiet = Quiet.IsChecked == true;
}
