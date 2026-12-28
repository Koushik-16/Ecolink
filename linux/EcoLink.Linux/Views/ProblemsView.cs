using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>Says what does not work and why, with buttons that repair it.</summary>
public sealed class ProblemsView : StackPanel
{
    private Device? _device;
    private readonly List<Problem> _shown = [];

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
        IsVisible = problems.Count > 0;
        // What is still true stays as it is, so that nothing jumps away under the mouse.
        for (var i = _shown.Count - 1; i >= 0; i--)
        {
            if (!problems.Any(p => p.IsSame(_shown[i]))) RemoveAt(i);
        }
        for (var i = 0; i < problems.Count; i++)
        {
            if (i < _shown.Count && problems[i].IsSame(_shown[i])) continue;
            _shown.Insert(i, problems[i]);
            Children.Insert(i, CardOf(problems[i]));
        }
        while (_shown.Count > problems.Count) RemoveAt(problems.Count);
    }

    private void RemoveAt(int index)
    {
        _shown.RemoveAt(index);
        Children.RemoveAt(index);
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
