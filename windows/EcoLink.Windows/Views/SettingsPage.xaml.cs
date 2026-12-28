using EcoLink.App.Services;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace EcoLink.App.Views;

public sealed partial class SettingsPage : Page
{
    private readonly DeviceHub _hub = App.Hub;

    private bool _starts;

    public SettingsPage()
    {
        InitializeComponent();
        WrapRow.MoveBelow(NameCard, NameActions, 520);
        NameBox.Text = _hub.DeviceName;
        IntroductionSwitch.IsOn = _hub.ConnectsDevices;
        ConnectedSwitch.IsOn = WindowsSettings.StaysConnected;
        SendToCard.Visibility = DevicesPage.If(SendTo.IsPossible);
        SendToSwitch.IsOn = SendTo.IsShown;
        NotificationSwitch.IsOn = PcNotifications.IsOn;
        BatterySwitch.IsOn = WindowsSettings.WarnsOfLowBattery;
        CallSwitch.IsOn = CallWindow.IsEnabled;
        foreach (var group in FeatureGroups.All) Features.Children.Add(SwitchOf(group));
        AwayDevice.Items.Add(new ComboBoxItem { Content = "Never", Tag = "" });
        foreach (var device in _hub.Devices) AwayDevice.Items.Add(new ComboBoxItem { Content = device.Label, Tag = device.Id });
        AwayDevice.SelectedItem = AwayDevice.Items.Cast<ComboBoxItem>().FirstOrDefault(i => (string)i.Tag == AwayLock.DeviceId) ?? AwayDevice.Items[0];
        Loaded += async (_, _) => StartupSwitch.IsOn = _starts = await WindowsSettings.StartsWithWindowsAsync();
        About.Text = $"EcoLink {DeviceHub.AppVersion}\nDevice ID {_hub.DeviceId}\nUDP port {_hub.Port}\nData folder {App.DataDirectory}";
    }

    private Grid SwitchOf(FeatureGroup group)
    {
        var button = new ToggleSwitch { IsOn = _hub.Uses(group.Id), MinWidth = 0 };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(button, group.Title);
        button.Toggled += (_, _) => _hub.SetUses(group.Id, button.IsOn);
        Grid.SetColumn(button, 1);
        return new Grid
        {
            ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition { Width = GridLength.Auto } },
            Children =
            {
                new StackPanel
                {
                    VerticalAlignment = VerticalAlignment.Center,
                    Children = { new TextBlock { Text = group.Title }, new TextBlock { Text = group.Detail, Style = (Style)Application.Current.Resources["SecondaryText"] } },
                },
                button,
            },
        };
    }

    private void OnNameChanged(object sender, TextChangedEventArgs e) =>
        SaveName.IsEnabled = NameBox.Text.Trim() is { Length: > 0 } name && name != _hub.DeviceName;

    private void OnSaveName(object sender, RoutedEventArgs e)
    {
        _hub.Rename(NameBox.Text);
        SaveName.IsEnabled = false;
    }

    private void OnIntroductionToggled(object sender, RoutedEventArgs e)
    {
        if (IntroductionSwitch.IsOn != _hub.ConnectsDevices) _hub.ConnectsDevices = IntroductionSwitch.IsOn;
    }

    private void OnConnectedToggled(object sender, RoutedEventArgs e)
    {
        if (ConnectedSwitch.IsOn == WindowsSettings.StaysConnected) return;
        WindowsSettings.StaysConnected = ConnectedSwitch.IsOn;
        App.StayAwake();
    }

    private void OnSendToToggled(object sender, RoutedEventArgs e)
    {
        if (SendToSwitch.IsOn != SendTo.IsShown) SendTo.Show(SendToSwitch.IsOn);
    }

    private async void OnNotificationsToggled(object sender, RoutedEventArgs e)
    {
        if (NotificationSwitch.IsOn == PcNotifications.IsOn) return;
        // Off again if it is forbidden in the privacy settings of Windows.
        NotificationSwitch.IsOn = await PcNotifications.SetAsync(NotificationSwitch.IsOn);
    }

    private void OnCallToggled(object sender, RoutedEventArgs e) => CallWindow.IsEnabled = CallSwitch.IsOn;
    private void OnBatteryToggled(object sender, RoutedEventArgs e) => WindowsSettings.WarnsOfLowBattery = BatterySwitch.IsOn;

    private void OnAwayDevice(object sender, SelectionChangedEventArgs e)
    {
        if (AwayDevice.SelectedItem is ComboBoxItem { Tag: string id } && id != AwayLock.DeviceId) AwayLock.DeviceId = id;
    }

    private async void OnStartupToggled(object sender, RoutedEventArgs e)
    {
        if (StartupSwitch.IsOn == _starts) return;
        StartupSwitch.IsOn = _starts = await WindowsSettings.SetStartsWithWindowsAsync(_starts = StartupSwitch.IsOn);
    }
}
