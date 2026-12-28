using Avalonia.Controls;
using EcoLink.Core;
using EcoLink.Linux.Services;

namespace EcoLink.Linux.Views;

public sealed class SettingsPage : PageView
{
    private readonly StackPanel _content = new() { MaxWidth = 900, Margin = new(24), Spacing = 8 };

    public SettingsPage() => Content = new ScrollViewer { HorizontalScrollBarVisibility = Avalonia.Controls.Primitives.ScrollBarVisibility.Disabled, Content = _content };

    /// <summary>Built each time, because other pages change some of the settings too.</summary>
    protected override void Start() => Build();

    protected override bool Follows(Device device, string? property) => false;

    private void Build()
    {
        _content.Children.Clear();
        void Add(Control control) => _content.Children.Add(control);
        Add(Ui.Text("Settings", "title"));

        var name = new TextBox { Text = Hub.DeviceName, Width = 200, MaxLength = 64 };
        Add(Ui.Card("Name of this PC", "Shown on your other devices. Saving reconnects them.", new WrapPanel
        {
            ItemSpacing = 8,
            Children =
            {
                name, Ui.Button("Save", () =>
                {
                    if (name.Text?.Trim() is { Length: > 0 } text && text != Hub.DeviceName) Hub.Rename(text);
                }),
            },
        }, below: true));
        Add(Ui.Card("Start when I sign in", "EcoLink waits in the background, so that your devices find this PC.", Ui.Switch(Autostart.IsOn, Autostart.Set)));
        Add(Ui.Card("Folder for received files", Hub.DownloadFolder, Ui.Button("Change", ChooseFolder)));
        Add(Ui.Card("Show a small window during calls", "It stays on top of everything. Drag it to any place on the screen.", Ui.Switch(CallWindow.IsWanted, on => CallWindow.IsWanted = on)));
        Add(Ui.Card("Connect my devices to each other", "Devices paired with this PC also connect to each other and to your other PCs, without another code.",
            Ui.Switch(Hub.ConnectsDevices, on => Hub.ConnectsDevices = on)));

        Add(Ui.Text("Features of this PC", "section"));
        Add(Ui.Text("What is off here works in neither direction, and your other devices no longer show it for this PC.", "secondary"));
        foreach (var group in FeatureGroups.All) Add(Ui.Card(group.Title, group.Detail, Ui.Switch(Hub.Uses(group.Id), on => Hub.SetUses(group.Id, on))));

        Add(Ui.Text("Commands", "section"));
        Add(Ui.Text("Your devices can start them here, after you allow it for the device.", "secondary"));
        foreach (var command in Hub.Commands.Items)
        {
            Add(Ui.Card(command.Name, command.Detail, command.IsOwn ? Ui.Button("Remove", () =>
            {
                Hub.Commands.Remove(command);
                Build();
            }) : null));
        }
        Add(Ui.Button("Add a command", AddCommand));

        Add(Ui.Text("About", "section"));
        Add(new SelectableTextBlock { Text = $"EcoLink {DeviceHub.AppVersion}\nDevice ID {Hub.DeviceId}\nUDP port {Hub.Port}\nData folder {App.DataDirectory}", TextWrapping = Avalonia.Media.TextWrapping.Wrap });
        Add(Ui.Button("Quit EcoLink", App.Quit));
    }

    private async void ChooseFolder()
    {
        if (await Ui.PickFolderAsync("Folder for received files") is not { } folder) return;
        if (!DeviceHub.CanSaveIn(folder))
        {
            App.Window.ShowDialog("This folder cannot be used", Ui.Text($"EcoLink may not write in {folder}."), null, ("Close", null));
            return;
        }
        Hub.ChangeDownloadFolder(folder);
        Build();
    }

    private void AddCommand()
    {
        var name = new TextBox { PlaceholderText = "Name, such as Start backup" };
        var program = new TextBox { PlaceholderText = "Program or web address" };
        var arguments = new TextBox { PlaceholderText = "Arguments (optional)" };
        var asks = new CheckBox { Content = "Ask on the device first" };
        App.Window.ShowDialog("Add a command", new StackPanel { Spacing = 8, Children = { name, program, arguments, asks } }, null, ("Add", () =>
        {
            var (title, target) = ((name.Text ?? "").Trim(), (program.Text ?? "").Trim());
            if (title.Length == 0 || target.Length == 0) return true;
            Hub.Commands.Save(new PcCommand(Guid.NewGuid().ToString("N"), title, target.Contains("://") ? "link" : "run", target, (arguments.Text ?? "").Trim(), asks.IsChecked == true));
            Build();
            return false;
        }), ("Cancel", null));
    }
}
