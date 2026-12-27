using Avalonia.Controls;
using Avalonia.Controls.Templates;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>What happened with the devices.</summary>
public sealed class HistoryPage : PageView
{
    private readonly ShownList<string> _items = [];

    public HistoryPage()
    {
        var head = new WrapPanel
        {
            ItemSpacing = 16, Margin = new(0, 0, 0, 12),
            Children =
            {
                Ui.Text("History", "title"),
                Ui.Button("Clear", () => App.Window.Ask("Clear the history?", "It is only on this PC.", "Clear", Hub.ClearLog)),
            },
        };
        DockPanel.SetDock(head, Dock.Top);
        var list = new ListBox
        {
            ItemsSource = _items, Background = Avalonia.Media.Brushes.Transparent, Classes = { "plain" },
            ItemTemplate = new FuncDataTemplate<string>((text, _) => Ui.Text(text ?? "")),
        };
        Content = new DockPanel { MaxWidth = 900, Margin = new(24), Children = { head, list } };
    }

    protected override void Start() => Hub.LogChanged += UpdateSoon;
    protected override void Stop() => Hub.LogChanged -= UpdateSoon;
    protected override bool Follows(Device device, string? property) => false;

    protected override async void Update() => _items.Show(await Task.Run(() => Hub.GetLog().Select(TextOf).ToList()));

    private static string TextOf(LogEntry entry)
    {
        var time = Format.Date(entry.AtMs).LocalDateTime;
        var text = entry.Kind switch
        {
            "paired" => $"{entry.DeviceName} was paired",
            "removed" => $"{entry.DeviceName} was removed",
            "connected" => $"{entry.DeviceName} connected",
            "disconnected" => $"{entry.DeviceName} disconnected",
            "sent" => $"{entry.Detail} sent to {entry.DeviceName}",
            "received" => $"{entry.Detail} received from {entry.DeviceName}",
            "synced" => $"{entry.Detail} synced with {entry.DeviceName}",
            "called" => $"You called {entry.DeviceName}",
            "command" => $"{entry.DeviceName} started \"{entry.Detail}\"",
            "called_us" => $"{entry.DeviceName} called this PC",
            _ => $"{entry.DeviceName} {entry.Kind}",
        };
        return $"{(time.Date == DateTime.Today ? $"{time:T}" : $"{time:g}")}   {text}";
    }
}
