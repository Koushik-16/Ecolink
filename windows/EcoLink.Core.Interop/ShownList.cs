using System.Collections.ObjectModel;
using System.Collections.Specialized;
using System.ComponentModel;

namespace EcoLink.Core;

/// <summary>
/// A list on the screen that changes only where it differs. A new ItemsSource instead would build every row again,
/// jump to the top and lose what the user is typing.
/// </summary>
public sealed class ShownList<T> : ObservableCollection<T>
{
    /// <summary>More changes than this are quicker as one.</summary>
    private const int MaxSteps = 30;

    public void Show(IReadOnlyList<T> items)
    {
        var same = EqualityComparer<T>.Default;
        var start = 0;
        while (start < Count && start < items.Count && same.Equals(this[start], items[start])) start++;
        var end = 0;
        while (end < Count - start && end < items.Count - start && same.Equals(this[^(end + 1)], items[^(end + 1)])) end++;
        var (old, now) = (Count - start - end, items.Count - start - end);
        if (Math.Max(old, now) > MaxSteps)
        {
            Items.Clear();
            foreach (var item in items) Items.Add(item);
            OnPropertyChanged(new PropertyChangedEventArgs(nameof(Count)));
            OnPropertyChanged(new PropertyChangedEventArgs("Item[]"));
            OnCollectionChanged(new NotifyCollectionChangedEventArgs(NotifyCollectionChangedAction.Reset));
            return;
        }
        for (var i = 0; i < Math.Min(old, now); i++)
        {
            if (!same.Equals(this[start + i], items[start + i])) this[start + i] = items[start + i];
        }
        for (var i = old - 1; i >= now; i--) RemoveAt(start + i);
        for (var i = old; i < now; i++) Insert(start + i, items[start + i]);
    }
}
