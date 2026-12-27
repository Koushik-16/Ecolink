using EcoLink.App.Services;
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
            StopCamera();
            _hub.Paired -= OnPaired;
            _hub.CodeClosed -= OnCodeClosed;
            _hub.NetworkChanged -= ShowNewCode;
            _hub.HideCode();
            App.Window.HideFromRecordings(false);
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
        StopCamera();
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
        // Whoever sees the code could pair a device of their own.
        App.Window.HideFromRecordings(visible == CodePanel);
        foreach (var panel in new UIElement[] { CodePanel, OtherPanel, DonePanel, ProblemText })
        {
            panel.Visibility = panel == visible ? Visibility.Visible : Visibility.Collapsed;
        }
    }

    private void OnNewCode(ContentDialog sender, ContentDialogButtonClickEventArgs args)
    {
        args.Cancel = true; // keeps the dialog open
        ShowNewCode();
    }

    // ---- Another PC --------------------------------------------------------

    private CameraScanner? _camera;

    /// <summary>The own code stays valid meanwhile, so that the other PC can also be the one that scans.</summary>
    private void OnOtherPc(object sender, RoutedEventArgs e)
    {
        _hub.NetworkChanged -= ShowNewCode;
        _timer.Stop();
        Show(OtherPanel);
        OtherCode.Focus(FocusState.Programmatic);
    }

    private async void OnScan(object sender, RoutedEventArgs e)
    {
        StopCamera();
        ShowOther("");
        var camera = _camera = new CameraScanner();
        ScanButton.IsEnabled = false;
        var source = new SoftwareBitmapSource();
        var isShowing = false;
        camera.Seen += picture =>
        {
            if (!DispatcherQueue.TryEnqueue(async () =>
            {
                using (picture)
                {
                    if (isShowing || _camera != camera) return;
                    isShowing = true;
                    await source.SetBitmapAsync(picture);
                    isShowing = false;
                }
            })) picture.Dispose();
        };
        camera.Found += code => DispatcherQueue.TryEnqueue(() =>
        {
            if (_camera != camera) return;
            StopCamera();
            Join(code);
        });
        var problem = await camera.StartAsync();
        if (_camera != camera) return;
        if (problem is not null)
        {
            StopCamera();
            ShowOther(problem);
            return;
        }
        Seen.Source = source;
        Seen.Visibility = Visibility.Visible;
    }

    private void StopCamera()
    {
        _camera?.Dispose();
        _camera = null;
        Seen.Visibility = Visibility.Collapsed;
        ScanButton.IsEnabled = true;
    }

    private void OnJoin(object sender, RoutedEventArgs e) => Join(OtherCode.Password.Trim());

    private void OnCodeKey(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        if (e.Key != Windows.System.VirtualKey.Enter) return;
        e.Handled = true;
        Join(OtherCode.Password.Trim());
    }

    private async void Join(string code)
    {
        if (code.Length == 0 || !JoinButton.IsEnabled) return;
        JoinButton.IsEnabled = false;
        ShowOther("Connecting…");
        try
        {
            await _hub.PairAsync(code);
            OtherCode.Password = "";
        }
        catch (CoreException e)
        {
            ShowOther(e switch
            {
                CoreException.InvalidCode => "This is not a code of EcoLink. Copy it again on the other PC.",
                CoreException.OwnCode => "This is the code of this PC. Use the one of the other PC.",
                CoreException.CodeExpired => "This code is no longer valid. Get a new one on the other PC.",
                CoreException.Unreachable => "The other PC cannot be reached. Both must be on the same network, and its firewall must allow EcoLink.",
                CoreException.SecondPc or CoreException.UnsupportedVersion => "Update EcoLink on the other PC. Several PCs need version 0.3 or newer on both.",
                CoreException.NoNetwork => "This PC is not connected to a network.",
                _ => $"The PCs could not be paired. {e.Message}",
            });
        }
        JoinButton.IsEnabled = true;
    }

    private void ShowOther(string text)
    {
        OtherProblem.Text = text;
        OtherProblem.Visibility = DevicesPage.IfText(text);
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
