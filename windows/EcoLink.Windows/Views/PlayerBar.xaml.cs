using System.ComponentModel;
using EcoLink.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;

namespace EcoLink.App.Views;

/// <summary>Shows and controls what a device plays.</summary>
public sealed partial class PlayerBar : UserControl
{
    private readonly DispatcherTimer _clock = new() { Interval = TimeSpan.FromMilliseconds(500) };
    /// <summary>Dragging the slider sends one jump, when it rests.</summary>
    private readonly DispatcherTimer _seek = new() { Interval = TimeSpan.FromMilliseconds(250) };
    private Device? _device;
    private byte[]? _artwork;
    private bool _updating;

    public PlayerBar()
    {
        InitializeComponent();
        _clock.Tick += (_, _) => ShowPosition();
        _seek.Tick += (_, _) =>
        {
            _seek.Stop();
            if (_device is not null) App.Hub.Play(_device, "seek", (long)Position.Value);
        };
        Loaded += (_, _) => Update();
        Unloaded += (_, _) => _clock.Stop();
    }

    public Device? Device
    {
        get => _device;
        set
        {
            if (_device is not null) _device.PropertyChanged -= OnDeviceChanged;
            _device = value;
            if (value is not null) value.PropertyChanged += OnDeviceChanged;
            Update();
        }
    }

    private void OnDeviceChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(Device.NowPlaying)) Update();
    }

    private void Update()
    {
        if (_device?.NowPlaying is not { } player)
        {
            _clock.Stop();
            return;
        }
        TitleText.Text = player.Title.Length > 0 ? player.Title : player.AppName;
        ArtistText.Text = string.Join(" · ", new[] { player.Artist, player.Title.Length > 0 ? player.AppName : "" }.Where(t => t.Length > 0));
        PlayIcon.Glyph = player.Playing ? "\uE769" : "\uE768";
        if (_artwork is null || !_artwork.AsSpan().SequenceEqual(player.ArtworkJpeg))
        {
            _artwork = player.ArtworkJpeg;
            Artwork.Source = Pictures.FromBytes(_artwork, 112);
        }
        // Live radio has no length.
        Timeline.Visibility = player.DurationMs > 0 ? Visibility.Visible : Visibility.Collapsed;
        _updating = true;
        Position.Maximum = Math.Max(player.DurationMs, 1);
        Position.StepFrequency = 1000;
        _updating = false;
        LengthText.Text = Time(player.DurationMs);
        ShowPosition();
        if (player.Playing && IsLoaded) _clock.Start();
        else _clock.Stop();
    }

    private void ShowPosition()
    {
        if (_device is null || _seek.IsEnabled) return;
        _updating = true;
        Position.Value = _device.PlayerPositionMs;
        _updating = false;
        PositionText.Text = Time(_device.PlayerPositionMs);
    }

    private void OnPosition(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_updating) return;
        PositionText.Text = Time((long)e.NewValue);
        _seek.Stop();
        _seek.Start();
    }

    private static string Time(long ms)
    {
        var time = TimeSpan.FromMilliseconds(Math.Clamp(ms, 0, 359_999_000));
        return time.TotalHours >= 1 ? $"{time:h\\:mm\\:ss}" : $"{time:m\\:ss}";
    }

    private void Send(string action)
    {
        if (_device is not null) App.Hub.Play(_device, action);
    }

    private void OnPrevious(object sender, RoutedEventArgs e) => Send("previous");
    private void OnNext(object sender, RoutedEventArgs e) => Send("next");
    private void OnPlayPause(object sender, RoutedEventArgs e) => Send(_device is { IsPlaying: true } ? "pause" : "play");
}
