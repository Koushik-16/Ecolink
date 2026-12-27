using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Foundation;

namespace EcoLink.App.Views;

/// <summary>Places its children side by side, and goes on in the next line when there is no room left.</summary>
public sealed partial class WrapRow : Panel
{
    private const double Spacing = 8;

    /// <summary>Moves <paramref name="actions"/>, the last column of a card, below its text when the card is narrower than <paramref name="room"/>.</summary>
    public static void MoveBelow(Grid card, FrameworkElement actions, double room)
    {
        var column = Grid.GetColumn(actions);
        card.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        card.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        card.SizeChanged += (_, e) =>
        {
            var isNarrow = e.NewSize.Width < room;
            Grid.SetRow(actions, isNarrow ? 1 : 0);
            Grid.SetColumn(actions, isNarrow ? 0 : column);
            Grid.SetColumnSpan(actions, isNarrow ? column + 1 : 1);
            actions.Margin = new Thickness(0, isNarrow ? 12 : 0, 0, 0);
        };
    }

    protected override Size MeasureOverride(Size available)
    {
        foreach (var child in Children) child.Measure(new Size(available.Width, double.PositiveInfinity));
        return Place(available.Width, arrange: false);
    }

    protected override Size ArrangeOverride(Size size)
    {
        Place(size.Width, arrange: true);
        return size;
    }

    private Size Place(double width, bool arrange)
    {
        double x = 0, y = 0, line = 0, widest = 0;
        foreach (var child in Children)
        {
            var wanted = child.DesiredSize;
            // Hidden ones take no room, and no space between them either.
            if (wanted.Width == 0) continue;
            if (x > 0 && x + wanted.Width > width) (x, y, line) = (0, y + line + Spacing, 0);
            if (arrange) child.Arrange(new Rect(x, y, wanted.Width, wanted.Height));
            widest = Math.Max(widest, x + wanted.Width);
            line = Math.Max(line, wanted.Height);
            x += wanted.Width + Spacing;
        }
        return new Size(widest, y + line);
    }
}
