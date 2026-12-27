using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Windows.Storage.Pickers;

namespace EcoLink.App.Views;

/// <summary>Shows and changes where received files are saved.</summary>
public sealed partial class ReceiveFolder : UserControl
{
    public ReceiveFolder()
    {
        InitializeComponent();
        WrapRow.MoveBelow(Box, Actions, 520);
        Show();
    }

    private void Show(string? problem = null)
    {
        FolderText.Text = App.Hub.DownloadFolder;
        Note.Text = problem ?? (App.Hub.IsDownloadFolderMissing
            ? "The folder you chose was not found, for example because its drive is not connected. Files are saved here for now."
            : "Your paired devices can look through this folder.");
    }

    private void OnOpen(object sender, RoutedEventArgs e) => FileActions.OpenFolder(App.Hub.DownloadFolder);

    private async void OnChoose(object sender, RoutedEventArgs e)
    {
        var picker = new FolderPicker(XamlRoot.ContentIslandEnvironment.AppWindowId);
        if (await picker.PickSingleFolderAsync() is not { } folder) return;
        if (!await Task.Run(() => DeviceHub.CanSaveIn(folder.Path)))
        {
            Show($"EcoLink cannot save files in {folder.Path}. Choose another folder.");
            return;
        }
        App.Hub.ChangeDownloadFolder(folder.Path);
        Show();
    }
}
