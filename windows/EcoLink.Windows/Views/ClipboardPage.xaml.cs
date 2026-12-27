using System.Collections.Specialized;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace EcoLink.App.Views;

public sealed partial class ClipboardPage : Page
{
    public ClipboardPage()
    {
        InitializeComponent();
        (Sends.IsOn, Receives.IsOn) = (Clips.Sends, Clips.Receives);
        _ready = true;
        Loaded += (_, _) =>
        {
            Clips.History.CollectionChanged += OnChanged;
            App.Hub.DayChanged += OnDayChanged;
            OnChanged(null, null);
        };
        Unloaded += (_, _) =>
        {
            Clips.History.CollectionChanged -= OnChanged;
            App.Hub.DayChanged -= OnDayChanged;
        };
    }

    private void OnDayChanged()
    {
        List.ItemsSource = null;
        OnChanged(null, null);
    }

    public ClipboardSync Clips { get; } = App.Hub.Clipboard;

    public static ImageSource? Picture(byte[] image) => Pictures.FromBytes(image, 300);

    private void OnChanged(object? sender, NotifyCollectionChangedEventArgs? e)
    {
        Empty.Visibility = Clips.History.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        ClearButton.IsEnabled = Clips.History.Count > 0;
        var search = Search.Text.Trim();
        object shown = search.Length == 0 ? Clips.History
            : Clips.History.Where(c => c.Text.Contains(search, StringComparison.CurrentCultureIgnoreCase)).ToList();
        if (!ReferenceEquals(List.ItemsSource, shown)) List.ItemsSource = shown;
    }

    private readonly bool _ready;

    private void OnToggled(object sender, RoutedEventArgs e)
    {
        if (_ready) (Clips.Sends, Clips.Receives) = (Sends.IsOn, Receives.IsOn);
    }

    private void OnSearch(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs e) => OnChanged(null, null);
    private void OnClear(object sender, RoutedEventArgs e) => Clips.Clear();
    private void OnRemove(object sender, RoutedEventArgs e) => Clips.Remove((ClipEntry)((FrameworkElement)sender).Tag);

    /// <summary>Goes to the other devices too, like any other copy.</summary>
    private void OnCopy(object sender, RoutedEventArgs e)
    {
        var entry = (ClipEntry)((FrameworkElement)sender).Tag;
        App.ClipboardService.Write(new ClipboardItem(entry.Text, entry.Html, entry.Image, false));
    }
}
