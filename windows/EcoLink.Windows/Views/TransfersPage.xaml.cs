using System.Collections.Specialized;
using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace EcoLink.App.Views;

public sealed partial class TransfersPage : Page
{
    public TransfersPage()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            Transfers.Items.CollectionChanged += OnItemsChanged;
            Transfers.Changed += Update;
            Update();
        };
        Unloaded += (_, _) =>
        {
            Transfers.Items.CollectionChanged -= OnItemsChanged;
            Transfers.Changed -= Update;
        };
    }

    public TransferList Transfers { get; } = App.Hub.Transfers;

    public static string Glyph(bool outgoing) => outgoing ? "\uE898" : "\uE896";

    private void OnItemsChanged(object? sender, NotifyCollectionChangedEventArgs e) => Update();

    private void Update()
    {
        PauseButton.Visibility = Show(Transfers.Items.Any(i => i.CanPause));
        ResumeButton.Visibility = Show(Transfers.Items.Any(i => i.CanResume));
        ShowList();
        Empty.Visibility = Transfers.Items.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        ClearButton.IsEnabled = Transfers.Items.Any(i => i.IsFinished);
    }

    private static Visibility Show(bool visible) => visible ? Visibility.Visible : Visibility.Collapsed;

    private void OnFilter(SelectorBar sender, SelectorBarSelectionChangedEventArgs e) => ShowList();

    private void ShowList()
    {
        if (List is null) return;
        Func<TransferItem, bool>? filter = Filter.SelectedItem?.Tag switch
        {
            "active" => i => i.IsUnfinished,
            "sent" => i => i is { Outgoing: true, State: TransferState.Done },
            "received" => i => i is { Outgoing: false, State: TransferState.Done },
            "failed" => i => i.State is TransferState.Failed or TransferState.Cancelled,
            _ => null,
        };
        if (filter is null)
        {
            // The list itself, so that it changes without being built again.
            if (!ReferenceEquals(List.ItemsSource, Transfers.Items)) List.ItemsSource = Transfers.Items;
            return;
        }
        var items = Transfers.Items.Where(filter).ToList();
        if (List.ItemsSource is not List<TransferItem> old || !old.SequenceEqual(items)) List.ItemsSource = items;
    }

    private void OnPauseAll(object sender, RoutedEventArgs e) => Transfers.PauseAll();
    private void OnResumeAll(object sender, RoutedEventArgs e) => Transfers.ResumeAll();

    private static TransferItem Item(object sender) => (TransferItem)((FrameworkElement)sender).Tag;

    private void OnPause(object sender, RoutedEventArgs e) => Transfers.Pause(Item(sender));
    private void OnResume(object sender, RoutedEventArgs e) => Transfers.Resume(Item(sender));
    private void OnRetry(object sender, RoutedEventArgs e) => Transfers.Retry(Item(sender));
    private void OnCancel(object sender, RoutedEventArgs e) => Transfers.Cancel(Item(sender));
    private void OnOpen(object sender, RoutedEventArgs e) => FileActions.Open(Item(sender).Path!);
    private void OnShow(object sender, RoutedEventArgs e) => FileActions.ShowInFolder(Item(sender).Path!);
    private void OnClear(object sender, RoutedEventArgs e) => Transfers.ClearFinished();
}
