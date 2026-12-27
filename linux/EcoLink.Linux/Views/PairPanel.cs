using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Input.Platform;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using EcoLink.Core;
using EcoLink.Linux.Services;
using QRCoder;

namespace EcoLink.Linux.Views;

/// <summary>Shows a pairing code and renews it, or takes the code that another PC shows.</summary>
internal sealed class PairPanel : StackPanel
{
    private static readonly TimeSpan CodeLifetime = TimeSpan.FromMinutes(2);
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromSeconds(1) };
    private readonly Image _picture = new() { Width = 240, Height = 240 };
    private readonly Border _paper;
    private readonly TextBlock _note = Ui.Text("", "secondary");
    private readonly TextBox _other = new() { PlaceholderText = "Code of the other PC", PasswordChar = '•' };
    private readonly Button _join;
    private readonly Button _scan;
    private readonly PictureView _seen = new() { Height = 200, IsVisible = false };
    private CameraScanner? _camera;
    private readonly TextBlock _problem = Ui.Text("");
    private readonly Button _again;
    /// <summary>It is a secret: never write it anywhere.</summary>
    private string _code = "";
    private DateTime _renewAt;

    public static void Show()
    {
        var panel = new PairPanel();
        App.Window.ShowDialog("Pair a device", panel, panel.Close, ("Close", null));
        panel.ShowNewCode();
    }

    private PairPanel()
    {
        Spacing = 10;
        // Dark on white, also in the dark theme: not every camera reads the opposite.
        _paper = new Border { Background = Brushes.White, Padding = new(8), CornerRadius = new(8), HorizontalAlignment = HorizontalAlignment.Center, Child = _picture };
        _again = Ui.Button("Get a new code", ShowNewCode);
        _join = Ui.Button("Connect", Join, accent: true);
        _scan = Ui.Button("Scan with the camera of this PC", Scan, "Camera");
        _scan.IsVisible = CameraScanner.IsPossible;
        _other.KeyDown += (_, e) =>
        {
            if (e.Key == Key.Enter) Join();
        };
        Children.AddRange(
        [
            Ui.Text("Open EcoLink on your phone or tablet and scan this code. Both devices must be on the same network or hotspot. Internet is not needed."),
            _paper, _note, _problem, _again,
            Ui.Button("Copy the code for another PC", async () =>
            {
                // It must not be shared with other devices or stay in a history.
                if (_code.Length > 0) await CopySecretAsync(_code);
                _note.Text = "Copied. Give it only to your own PC: whoever has it can connect while it is shown.";
            }),
            Ui.Text("Connect to another PC", "section"),
            Ui.Text("Press Pair a device on the other PC. Then point the camera of this PC at its code, or copy the code there and paste it here.", "secondary"),
            _scan, _seen,
            new Grid { ColumnDefinitions = new ColumnDefinitions("*,Auto"), ColumnSpacing = 8, Children = { _other, _join } },
        ]);
        Grid.SetColumn(_join, 1);
        _timer.Tick += (_, _) => UpdateTimeLeft();
        App.Hub.Paired += OnPaired;
        App.Hub.CodeClosed += OnCodeClosed;
        App.Hub.NetworkChanged += ShowNewCode;
    }

    private static async Task CopySecretAsync(string code)
    {
        if (App.Clipboard is { } clipboard) await clipboard.SetAsync(new ClipboardItem(code, "", [], true));
        else if (App.Window.Clipboard is { } plain) await plain.SetTextAsync(code);
    }

    private void Close()
    {
        StopCamera();
        _timer.Stop();
        App.Hub.Paired -= OnPaired;
        App.Hub.CodeClosed -= OnCodeClosed;
        App.Hub.NetworkChanged -= ShowNewCode;
        App.Hub.HideCode();
        _code = "";
    }

    private void ShowNewCode()
    {
        try
        {
            _code = App.Hub.ShowCode(CodeLifetime).Text;
        }
        catch (CoreException e)
        {
            ShowProblem(e is CoreException.NoNetwork
                ? "This PC is not connected to a network. Connect it to the Wi-Fi your phone uses or to a hotspot of another device, and try again."
                : $"A code could not be created. {e.Message}");
            return;
        }
        // Renewed a little early, so a code is never scanned in its last moment.
        _renewAt = DateTime.UtcNow + CodeLifetime - TimeSpan.FromSeconds(10);
        using var data = QRCodeGenerator.GenerateQrCode(_code, QRCodeGenerator.ECCLevel.M);
        _picture.Source = new Bitmap(new MemoryStream(new PngByteQRCode(data).GetGraphic(8)));
        ShowPicture(true);
        UpdateTimeLeft();
        _timer.Start();
    }

    private void ShowPicture(bool shown)
    {
        _paper.IsVisible = _note.IsVisible = shown;
        _problem.IsVisible = _again.IsVisible = !shown;
    }

    private void ShowProblem(string text)
    {
        _timer.Stop();
        _problem.Text = text;
        ShowPicture(false);
    }

    private void UpdateTimeLeft()
    {
        var left = _renewAt - DateTime.UtcNow;
        if (left <= TimeSpan.Zero) ShowNewCode();
        else _note.Text = $"New code in {left:m\\:ss}";
    }

    private void OnCodeClosed() => ShowProblem("This code was turned off after several failed attempts. Get a new code to try again.");

    private static void OnPaired(Device device) =>
        App.Window.ShowDialog($"{device.Name} is paired", Ui.Text("It connects by itself from now on. You choose in its settings what it may do."), null, ("Done", null));

    // ---- Camera ------------------------------------------------------------

    private void Scan()
    {
        StopCamera();
        _seen.Start(CameraScanner.Width, CameraScanner.Height);
        var picture = new byte[CameraScanner.Width * CameraScanner.Height * 4];
        CameraScanner? camera = null;
        camera = _camera = CameraScanner.Start(
            gray =>
            {
                for (var i = 0; i < gray.Length; i++) (picture[i * 4], picture[i * 4 + 1], picture[i * 4 + 2], picture[i * 4 + 3]) = (gray[i], gray[i], gray[i], 255);
                _seen.Show(picture);
            },
            code => Dispatcher.UIThread.Post(() =>
            {
                if (_camera is null || _camera != camera) return;
                StopCamera();
                _other.Text = code;
                Join();
            }),
            () => Dispatcher.UIThread.Post(() =>
            {
                if (_camera is null || _camera != camera) return;
                StopCamera();
                ShowProblem("The camera cannot be used. Close other programs that use it, or paste the code instead.");
            }));
        (_seen.IsVisible, _scan.IsVisible) = (_camera is not null, _camera is null);
    }

    private void StopCamera()
    {
        _camera?.Dispose();
        _camera = null;
        (_seen.IsVisible, _scan.IsVisible) = (false, CameraScanner.IsPossible);
    }

    private async void Join()
    {
        var code = (_other.Text ?? "").Trim();
        if (code.Length == 0 || !_join.IsEnabled) return;
        _join.IsEnabled = false;
        try
        {
            await App.Hub.PairAsync(code);
            _other.Text = "";
        }
        catch (CoreException e)
        {
            ShowProblem(e switch
            {
                CoreException.InvalidCode => "This is not a code of EcoLink. Copy it again on the other PC.",
                CoreException.OwnCode => "This is the code of this PC. Paste the one of the other PC.",
                CoreException.CodeExpired => "This code is no longer valid. Copy a new one on the other PC.",
                CoreException.Unreachable => "The other PC cannot be reached. Both must be on the same network, and its firewall must allow EcoLink.",
                CoreException.SecondPc or CoreException.UnsupportedVersion => "Update EcoLink on the other PC. Several PCs need version 0.3 or newer on both.",
                CoreException.NoNetwork => "This PC is not connected to a network.",
                _ => $"The PCs could not be paired. {e.Message}",
            });
        }
        finally
        {
            _join.IsEnabled = true;
        }
    }
}
