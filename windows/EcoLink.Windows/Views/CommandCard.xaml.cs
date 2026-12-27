using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;

namespace EcoLink.App.Views;

/// <summary>The commands that other devices can start on this PC.</summary>
public sealed partial class CommandCard : UserControl
{
    private static readonly (string Kind, string Name)[] Kinds =
    [
        ("run", "Open a program, file or folder"), ("link", "Open a web page"),
        ("lock", "Lock"), ("sleep", "Sleep"), ("hibernate", "Hibernate"), ("restart", "Restart"), ("shut_down", "Shut down"),
    ];
    private readonly CommandBook _commands = App.Hub.Commands;

    public CommandCard()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            _commands.Changed += Show;
            Show();
        };
        Unloaded += (_, _) => _commands.Changed -= Show;
    }

    private void Show() => List.ItemsSource = _commands.Items;

    public static string Describe(string detail, bool confirm) =>
        string.Join(" · ", new[] { detail, confirm ? "asks first" : "" }.Where(t => t.Length > 0));

    public static string Label(string action, string name) => $"{action} {name}";

    private void OnAdd(object sender, RoutedEventArgs e) => Edit(new PcCommand(Guid.NewGuid().ToString("N"), "", "run"));
    private void OnEdit(object sender, RoutedEventArgs e) => Edit((PcCommand)((FrameworkElement)sender).Tag);
    private void OnRemove(object sender, RoutedEventArgs e) => _commands.Remove((PcCommand)((FrameworkElement)sender).Tag);

    private async void Edit(PcCommand command)
    {
        var kind = new ComboBox { Header = "What it does", HorizontalAlignment = HorizontalAlignment.Stretch };
        foreach (var (id, name) in Kinds) kind.Items.Add(new ComboBoxItem { Content = name, Tag = id });
        var title = new TextBox { Header = "Name", Text = command.Name, MaxLength = 64 };
        var target = new TextBox { Text = command.Target };
        var browse = new Button { Content = "Choose a file…" };
        var arguments = new TextBox { Header = "Arguments (optional)", Text = command.Arguments };
        var confirm = new CheckBox { Content = "The device asks before it starts this", IsChecked = command.Confirm };
        string Kind() => (string)((ComboBoxItem)kind.SelectedItem).Tag;
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = command.Name.Length > 0 ? "Change the command" : "New command",
            PrimaryButtonText = "Save",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
            Content = new ScrollViewer { Content = new StackPanel { Spacing = 12, MinWidth = 380, Children = { kind, title, target, browse, arguments, confirm } } },
        };
        void Update()
        {
            var own = Kind() is "run" or "link";
            target.Visibility = DevicesPage.If(own);
            target.Header = Kind() == "link" ? "Web address" : "Program, file or folder";
            browse.Visibility = arguments.Visibility = DevicesPage.If(Kind() == "run");
            dialog.IsPrimaryButtonEnabled = title.Text.Trim().Length > 0 && Kind() switch
            {
                "link" => Uri.TryCreate(target.Text.Trim(), UriKind.Absolute, out var link) && link.Scheme is "http" or "https",
                "run" => target.Text.Trim().Length > 0,
                _ => true,
            };
        }
        kind.SelectionChanged += (_, _) =>
        {
            if (!Kinds.Any(k => k.Name == title.Text) && title.Text.Length > 0) Update();
            else title.Text = Kind() is "run" or "link" ? "" : Kinds.First(k => k.Kind == Kind()).Name;
            Update();
        };
        title.TextChanged += (_, _) => Update();
        target.TextChanged += (_, _) => Update();
        browse.Click += async (_, _) =>
        {
            var file = await new FileOpenPicker(XamlRoot.ContentIslandEnvironment.AppWindowId).PickSingleFileAsync();
            if (file is null) return;
            target.Text = file.Path;
            if (title.Text.Length == 0) title.Text = Path.GetFileNameWithoutExtension(file.Path);
        };
        kind.SelectedIndex = Math.Max(0, Array.FindIndex(Kinds, k => k.Kind == command.Kind));
        Update();
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
        var own = Kind() is "run" or "link";
        _commands.Save(new PcCommand(command.Id, title.Text.Trim(), Kind(), own ? target.Text.Trim().Trim('"') : "",
            Kind() == "run" ? arguments.Text.Trim() : "", confirm.IsChecked == true));
    }
}
