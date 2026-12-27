using System.Collections.Specialized;
using System.Runtime.CompilerServices;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Navigation;
using Windows.System;

namespace EcoLink.App.Views;

public sealed record NotificationAction(NotificationItem Item, uint Index, string Title);

public sealed class NotificationCard(NotificationItem item)
{
    public NotificationItem Item { get; } = item;
    public ImageSource? Icon { get; } = Pictures.FromBytes(item.Info.IconPng, 64);
    public Visibility NoIcon => Item.Info.IconPng.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
    public bool IsMuted => App.Hub.Notifications.IsMuted(Item.Info.AppId);
    public int ReplyButton { get; } = Array.FindIndex(item.Info.Buttons, b => b.AcceptsText);
    public Visibility CanReply => ReplyButton >= 0 ? Visibility.Visible : Visibility.Collapsed;
    public IReadOnlyList<NotificationAction> Buttons { get; } =
        item.Info.Buttons.Index().Where(b => !b.Item.AcceptsText)
            .Select(b => new NotificationAction(item, (uint)b.Index, b.Item.Title)).ToList();
}

public sealed partial class NotificationsPage : Page
{
    private readonly NotificationList _notifications = App.Hub.Notifications;
    private readonly ShownList<NotificationCard> _cards = [];
    /// <summary>One card for each notification, so that a new one does not disturb a reply to another.</summary>
    private readonly ConditionalWeakTable<NotificationItem, NotificationCard> _known = [];

    public NotificationsPage()
    {
        InitializeComponent();
        NavigationCacheMode = NavigationCacheMode.Enabled;
        List.ItemsSource = _cards;
        Loaded += (_, _) =>
        {
            _notifications.Items.CollectionChanged += OnChanged;
            Quiet.IsOn = _notifications.IsQuiet;
            var from = App.Hub.Devices.Select(d => new Sender(d, d.Label)).Prepend(new Sender(null, "All devices")).ToList();
            if (From.ItemsSource is not List<Sender> old || !old.SequenceEqual(from))
            {
                var chosen = (From.SelectedItem as Sender)?.Device;
                From.ItemsSource = from;
                From.SelectedItem = from.Find(f => f.Device == chosen) ?? from[0];
            }
            Update();
        };
        Unloaded += (_, _) => _notifications.Items.CollectionChanged -= OnChanged;
    }

    private void OnChanged(object? sender, NotifyCollectionChangedEventArgs e) => Update();
    private void OnSearch(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs e) => Update();

    private void Update()
    {
        var search = Search.Text.Trim();
        bool Matches(string text) => text.Contains(search, StringComparison.CurrentCultureIgnoreCase);
        var cards = _notifications.Items
            .Where(i => From.SelectedItem is not Sender { Device: { } from } || i.Device == from)
            .Where(i => search.Length == 0 || Matches(i.Info.Title) || Matches(i.Info.Text) || Matches(i.Source))
            .Select(i => _known.GetValue(i, item => new NotificationCard(item))).ToList();
        ClearButton.IsEnabled = cards.Count > 0;
        _cards.Show(cards);
        Empty.Visibility = cards.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    /// <summary>One device, or all.</summary>
    public sealed record Sender(Device? Device, string Label);

    private void OnFrom(object sender, SelectionChangedEventArgs e) => Update();
    private void OnQuiet(object sender, RoutedEventArgs e) => _notifications.IsQuiet = Quiet.IsOn;

    /// <summary>Only what is shown, so a search or a device limits it.</summary>
    private void OnClear(object sender, RoutedEventArgs e) =>
        _notifications.DismissAll(_cards.Select(c => c.Item).ToList());

    private static NotificationCard Card(object sender) => (NotificationCard)((FrameworkElement)sender).Tag;

    private void OnButton(object sender, RoutedEventArgs e)
    {
        var action = (NotificationAction)((FrameworkElement)sender).Tag;
        _notifications.Press(action.Item, action.Index);
    }

    private void OnReplyKey(object sender, KeyRoutedEventArgs e)
    {
        var box = (TextBox)sender;
        if (e.Key != VirtualKey.Enter || box.Text.Trim().Length == 0) return;
        _notifications.Press(Card(sender).Item, (uint)Card(sender).ReplyButton, box.Text.Trim());
        box.Text = "";
        e.Handled = true;
    }

    private void OnMute(object sender, RoutedEventArgs e)
    {
        _known.Clear();
        _notifications.SetMuted(Card(sender).Item.Info.AppId, ((Microsoft.UI.Xaml.Controls.Primitives.ToggleButton)sender).IsChecked == true);
        Update();
    }

    private void OnDismiss(object sender, RoutedEventArgs e) => _notifications.Dismiss(Card(sender).Item);
}

internal static class Pictures
{
    public static ImageSource? FromBytes(byte[] data, int width)
    {
        if (data.Length == 0) return null;
        var picture = new BitmapImage { DecodePixelWidth = width };
        _ = picture.SetSourceAsync(new MemoryStream(data).AsRandomAccessStream());
        return picture;
    }
}
