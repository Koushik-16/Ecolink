using EcoLink.Core;
using Microsoft.UI.Xaml.Controls;

namespace EcoLink.App.Views;

/// <summary>Says what does not work and why, with buttons that repair it.</summary>
public sealed partial class ProblemsView : UserControl
{
    private readonly StackPanel _list = new() { Spacing = 8 };
    private Device? _device;
    private readonly List<Problem> _shown = [];

    public ProblemsView()
    {
        Content = _list;
        IsTabStop = false;
        Loaded += (_, _) =>
        {
            if (App.Problems is not { } problems) return;
            problems.Changed += Show;
            Show();
        };
        Unloaded += (_, _) =>
        {
            if (App.Problems is { } problems) problems.Changed -= Show;
        };
    }

    /// <summary>Without one, it shows the problems of this PC.</summary>
    public Device? Device
    {
        get => _device;
        set
        {
            _device = value;
            Show();
        }
    }

    private void Show()
    {
        if (App.Problems is not { } finder) return;
        var problems = _device is null ? finder.Items : finder.For(_device);
        // What is still true stays as it is, so that nothing jumps away under the mouse.
        for (var i = _shown.Count - 1; i >= 0; i--)
        {
            if (problems.Any(p => p.IsSame(_shown[i]))) continue;
            _shown.RemoveAt(i);
            _list.Children.RemoveAt(i);
        }
        for (var i = 0; i < problems.Count; i++)
        {
            if (i < _shown.Count && problems[i].IsSame(_shown[i])) continue;
            _shown.Insert(i, problems[i]);
            _list.Children.Insert(i, BarOf(finder, problems[i]));
        }
        while (_shown.Count > problems.Count)
        {
            _shown.RemoveAt(problems.Count);
            _list.Children.RemoveAt(problems.Count);
        }
        Visibility = DevicesPage.If(problems.Count > 0);
    }

    private static InfoBar BarOf(ProblemList finder, Problem problem)
    {
        var bar = new InfoBar
        {
            IsOpen = true, Severity = problem.Causes.Length > 0 ? InfoBarSeverity.Warning : InfoBarSeverity.Informational,
            Title = problem.Title, Message = problem.Details,
        };
        bar.CloseButtonClick += (_, _) => finder.Hide(problem);
        if (problem.Fixes.Length == 0) return bar;
        var row = new WrapRow { Margin = new(0, 0, 0, 16) };
        foreach (var fix in problem.Fixes)
        {
            var button = new Button { Content = fix.Title };
            button.Click += async (_, _) =>
            {
                button.IsEnabled = false;
                try
                {
                    await finder.RunAsync(fix);
                }
                catch (Exception e) when (e is System.Runtime.InteropServices.COMException or UnauthorizedAccessException or CoreException)
                {
                    bar.Message = $"{problem.Details}\nThat did not work: {e.Message}";
                }
                button.IsEnabled = true;
            };
            row.Children.Add(button);
        }
        bar.Content = row;
        return bar;
    }
}
