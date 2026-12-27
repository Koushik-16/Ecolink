using Avalonia;
using Avalonia.Controls;
using Avalonia.Data.Converters;
using Avalonia.Input;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform.Storage;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>Small pieces that several pages use.</summary>
internal static class Ui
{
    public static readonly IValueConverter KindIcon = new FuncValueConverter<DeviceKind, Geometry?>(kind =>
        Shape(kind switch { DeviceKind.Pc => "Pc", DeviceKind.Tablet => "Tablet", _ => "Phone" }));

    public static readonly IValueConverter HasText = new FuncValueConverter<string?, bool>(text => !string.IsNullOrEmpty(text));

    /// <summary>A PNG or JPEG file in memory. Null if there is none or it is damaged.</summary>
    public static readonly IValueConverter Picture = new FuncValueConverter<byte[]?, Bitmap?>(bytes => PictureOf(bytes, 160));

    public static Geometry? Shape(string name) => Application.Current!.TryGetResource(name, null, out var shape) ? shape as Geometry : null;

    public static PathIcon Icon(string name, double size = 18) => new() { Data = Shape(name)!, Width = size, Height = size };

    public static TextBlock Text(string text, string style = "") => new() { Text = text, Classes = { style.Length > 0 ? style : "body" }, TextWrapping = TextWrapping.Wrap };

    public static Button Button(string title, Action click, string icon = "", bool accent = false)
    {
        var button = new Button
        {
            Content = icon.Length == 0 ? title : new StackPanel
            {
                Orientation = Orientation.Horizontal, Spacing = 8,
                Children = { Icon(icon, 16), new TextBlock { Text = title } },
            },
        };
        if (accent) button.Classes.Add("accent");
        Avalonia.Automation.AutomationProperties.SetName(button, title);
        button.Click += (_, _) => click();
        return button;
    }

    /// <summary>One setting: what it does on the left, how to change it on the right.</summary>
    /// <param name="below">For something wide: it stands under the text.</param>
    public static Border Card(string title, string detail, Control? action = null, bool below = false)
    {
        var words = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Children = { Text(title) } };
        if (detail.Length > 0) words.Children.Add(Text(detail, "secondary"));
        var grid = new Grid { ColumnDefinitions = new ColumnDefinitions("*,Auto"), ColumnSpacing = 16, Children = { words } };
        if (action is not null)
        {
            Avalonia.Automation.AutomationProperties.SetName(action, title);
            if (below)
            {
                action.Margin = new Thickness(0, 8, 0, 0);
                words.Children.Add(action);
            }
            else
            {
                Grid.SetColumn(action, 1);
                action.VerticalAlignment = VerticalAlignment.Center;
                grid.Children.Add(action);
            }
        }
        return new Border { Classes = { "card" }, Child = grid };
    }

    public static ToggleSwitch Switch(bool isOn, Action<bool> changed)
    {
        var button = new ToggleSwitch { IsChecked = isOn, OnContent = "", OffContent = "", MinWidth = 0 };
        button.IsCheckedChanged += (_, _) => changed(button.IsChecked == true);
        return button;
    }

    public static Bitmap? PictureOf(byte[]? bytes, int width)
    {
        if (bytes is null or { Length: 0 }) return null;
        try
        {
            return Bitmap.DecodeToWidth(new MemoryStream(bytes), width);
        }
        catch (Exception e) when (e is ArgumentException or InvalidOperationException or NullReferenceException)
        {
            return null;
        }
    }

    // ---- Files -------------------------------------------------------------

    /// <summary>Asks for files and sends them. They wait if the device is offline.</summary>
    public static async Task PickAndSendAsync(Device device)
    {
        var files = await App.Window.StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions { AllowMultiple = true, Title = $"Send to {device.Name}" });
        await SendAsync(device, files);
    }

    public static async Task SendAsync(Device device, IEnumerable<IStorageItem> items)
    {
        var paths = items.Select(i => i.TryGetLocalPath()).OfType<string>().ToList();
        if (paths.Count > 0 && await App.Hub.Transfers.SendAsync(device, paths) > 0) App.Window.Open("transfers");
    }

    public static async Task<string?> PickFolderAsync(string title)
    {
        var folders = await App.Window.StorageProvider.OpenFolderPickerAsync(new FolderPickerOpenOptions { Title = title });
        return folders is [var folder] ? folder.TryGetLocalPath() : null;
    }

    /// <summary>Files dropped on the control go to the device.</summary>
    public static void AcceptFiles(Control control, Func<Device?> device)
    {
        DragDrop.SetAllowDrop(control, true);
        control.AddHandler(DragDrop.DragOverEvent, (_, e) =>
            e.DragEffects = device() is not null && e.DataTransfer.Contains(DataFormat.File) ? DragDropEffects.Copy : DragDropEffects.None);
        control.AddHandler(DragDrop.DropEvent, async (_, e) =>
        {
            if (device() is { } target && e.DataTransfer.TryGetFiles() is { } files) await SendAsync(target, files);
        });
    }
}
