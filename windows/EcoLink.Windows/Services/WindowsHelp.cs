using EcoLink.Core;
using Windows.Devices.Radios;

namespace EcoLink.App.Services;

/// <summary>Finds and repairs what only Windows knows: the firewall, the network and Bluetooth.</summary>
internal sealed class WindowsHelp : SystemHelp
{
    public override Fix OpenNetworkSettings { get; } = new("Network settings", async () => await Windows.System.Launcher.LaunchUriAsync(new Uri("ms-settings:network")));

    public override Fix ChooseFolder { get; } = new("Choose a folder", async () =>
    {
        var picker = new Microsoft.Windows.Storage.Pickers.FolderPicker(App.Window.AppWindow.Id);
        if (await picker.PickSingleFolderAsync() is { } folder && await Task.Run(() => DeviceHub.CanSaveIn(folder.Path))) App.Hub.ChangeDownloadFolder(folder.Path);
    });

    public override IEnumerable<Problem> Find()
    {
        TurnOnBluetooth = FindRadioThatIsOff() is { } radio ? new("Turn on Bluetooth", async () => await radio.SetStateAsync(RadioState.On)) : null;
        // The package has its own firewall rule.
        AllowInFirewall = WindowsSettings.IsPackaged || Firewall.Allows(Environment.ProcessPath!) ? null
            : new("Allow EcoLink", async () => await Firewall.AllowAsync(Environment.ProcessPath!));
        return AllowInFirewall is { } allow
            ? [new("firewall", "Your devices may not reach this PC", "Windows Firewall does not let EcoLink receive connections on every network. Windows asks for an administrator when you allow it.",
                ["EcoLink was not allowed when it started for the first time.", "The program file was moved or is a new version.", "It was allowed for one kind of network only; hotspots of this PC need all of them."], [allow])]
            : [];
    }

    private static Radio? FindRadioThatIsOff()
    {
        try
        {
            var radios = Radio.GetRadiosAsync().AsTask().GetAwaiter().GetResult();
            return radios.FirstOrDefault(r => r is { Kind: RadioKind.Bluetooth, State: RadioState.Off });
        }
        catch (Exception e) when (e is System.Runtime.InteropServices.COMException or UnauthorizedAccessException)
        {
            return null;
        }
    }
}
