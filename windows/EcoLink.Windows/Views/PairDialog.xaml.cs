using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using QRCoder;
using Windows.ApplicationModel.DataTransfer;

namespace EcoLink.App.Views;

/// <summary>Shows a pairing code and renews it until a device was paired or the dialog closes.</summary>
public sealed partial class PairDialog : ContentDialog
{
    private static readonly TimeSpan CodeLifetime = TimeSpan.FromMinutes(2);
    private readonly DeviceHub _hub = App.Hub;
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromSeconds(1) };
    private string _code = "";
    private DateTime _renewAt;

    public PairDialog()
    {
        InitializeComponent();
        _timer.Tick += (_, _) => UpdateTimeLeft();
        Opened += (_, _) =>
        {
            _hub.Paired += OnPaired;
            _hub.CodeClosed += OnCodeClosed;
            _hub.NetworkChanged += ShowNewCode;
            ShowNewCode();
        };
        Closed += (_, _) =>
        {
            _timer.Stop();
            _hub.Paired -= OnPaired;
            _hub.CodeClosed -= OnCodeClosed;
            _hub.NetworkChanged -= ShowNewCode;
            _hub.HideCode();
        };
    }

    private async void ShowNewCode()
    {
        try
        {
            _code = _hub.ShowCode(CodeLifetime).Text;
        }
        catch (CoreException e)
        {
            ShowProblem(e is CoreException.NoNetwork
                ? "This PC is not connected to a network. Connect it to the Wi-Fi your phone uses or to a hotspot of another device, or turn on the hotspot of this PC, and try again."
                : $"A code could not be created. {e.Message}");
            return;
        }
        // Renewed a little early, so a code is never scanned in its last moment.
        _renewAt = DateTime.UtcNow + CodeLifetime - TimeSpan.FromSeconds(10);
        using var data = QRCodeGenerator.GenerateQrCode(_code, QRCodeGenerator.ECCLevel.M);
        using var stream = new MemoryStream(new PngByteQRCode(data).GetGraphic(8));
        var image = new BitmapImage();
        await image.SetSourceAsync(stream.AsRandomAccessStream());
        CodeImage.Source = image;
        PrimaryButtonText = "";
        Show(CodePanel);
        UpdateTimeLeft();
        _timer.Start();
    }

    private void UpdateTimeLeft()
    {
        var left = _renewAt - DateTime.UtcNow;
        if (left <= TimeSpan.Zero) ShowNewCode();
        else TimeLeft.Text = $"New code in {left:m\\:ss}";
    }

    private void OnPaired(Device device)
    {
        _hub.NetworkChanged -= ShowNewCode;
        _timer.Stop();
        DoneText.Text = $"{device.Name} is paired";
        PrimaryButtonText = "";
        CloseButtonText = "Done";
        Show(DonePanel);
    }

    private void OnCodeClosed() =>
        ShowProblem("This code was turned off after several failed attempts. Get a new code to try again.");

    private void ShowProblem(string text)
    {
        _timer.Stop();
        ProblemText.Text = text;
        PrimaryButtonText = "Get a new code";
        Show(ProblemText);
    }

    private void Show(UIElement visible)
    {
        foreach (var panel in new UIElement[] { CodePanel, DonePanel, ProblemText })
        {
            panel.Visibility = panel == visible ? Visibility.Visible : Visibility.Collapsed;
        }
    }

    private void OnNewCode(ContentDialog sender, ContentDialogButtonClickEventArgs args)
    {
        args.Cancel = true; // keeps the dialog open
        ShowNewCode();
    }

    private void OnCopy(object sender, RoutedEventArgs e)
    {
        var package = new DataPackage();
        package.SetText(_code);
        // The code is a secret, so keep it out of the clipboard history and other devices.
        Clipboard.SetContentWithOptions(package, new ClipboardContentOptions
        {
            IsAllowedInHistory = false,
            IsRoamable = false,
        });
    }
}
