using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>Says what does not work and why, with buttons that repair it.</summary>
public sealed class ProblemsView : StackPanel
{
    private Device? _device;
    private string _shown = "";

    public ProblemsView() => Spacing = 8;

    /// <summary>Also shows the problems of this PC while there is no device.</summary>
    public bool ForPc { get; init; }

    public Device? Device
    {
        get => _device;
        set
        {
            _device = value;
            Show();
        }
    }

    protected override void OnAttachedToVisualTree(VisualTreeAttachmentEventArgs e)
    {
        base.OnAttachedToVisualTree(e);
        App.Problems.Changed += Show;
        Show();
    }

    protected override void OnDetachedFromVisualTree(VisualTreeAttachmentEventArgs e)
    {
        App.Problems.Changed -= Show;
        base.OnDetachedFromVisualTree(e);
    }

    private void Show()
    {
        var problems = _device is not null ? App.Problems.For(_device) : ForPc ? App.Problems.Items : [];
        // The same buttons stay, so that nothing jumps away under the mouse.
        var texts = string.Join('\n', problems.Select(p => $"{p.Title} {p.Details} {string.Join(' ', p.Fixes.Select(f => f.Title))}"));
        IsVisible = problems.Count > 0;
        if (texts == _shown) return;
        _shown = texts;
        Children.Clear();
        foreach (var problem in problems) Children.Add(CardOf(problem));
    }

    private static Border CardOf(Problem problem)
    {
        var buttons = new WrapPanel { ItemSpacing = 8, LineSpacing = 8 };
        foreach (var fix in problem.Fixes)
        {
            Button? button = null;
            button = Ui.Button(fix.Title, async () =>
            {
                button!.IsEnabled = false;
                try
                {
                    await App.Problems.RunAsync(fix);
                }
                finally
                {
                    button.IsEnabled = true;
                }
            });
            buttons.Children.Add(button);
        }
        var hide = Ui.Button("Hide", () => App.Problems.Hide(problem));
        hide.Classes.Add("quiet");
        buttons.Children.Add(hide);
        return new Border
        {
            Classes = { "warning" },
            Child = new StackPanel { Spacing = 8, Children = { Ui.Text(problem.Title, "strong"), Ui.Text(problem.Details, "secondary"), buttons } },
            HorizontalAlignment = HorizontalAlignment.Stretch,
        };
    }
}
