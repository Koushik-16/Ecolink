using System.Collections.Specialized;
using System.ComponentModel;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Threading;
using Avalonia.VisualTree;
using EcoLink.Core;

namespace EcoLink.Linux.Views;

/// <summary>One page of the main window. It follows the devices only while it is shown.</summary>
public abstract class PageView : UserControl
{
    private bool _updates;

    protected static DeviceHub Hub => App.Hub;

    /// <param name="target">What the page should show, for example a device.</param>
    public virtual void Open(object? target)
    {
    }

    /// <summary>The page appears.</summary>
    protected virtual void Start()
    {
    }

    protected virtual void Stop()
    {
    }

    /// <summary>Devices were added, removed or changed. Many changes at once cause one update.</summary>
    protected virtual void Update()
    {
    }

    /// <summary>Whether a change of this property matters for <see cref="Update"/>.</summary>
    protected virtual bool Follows(Device device, string? property) => property == nameof(Device.Features) || property == nameof(Device.IsConnected);

    protected override void OnAttachedToVisualTree(VisualTreeAttachmentEventArgs e)
    {
        base.OnAttachedToVisualTree(e);
        Hub.Devices.CollectionChanged += OnDevicesChanged;
        foreach (var device in Hub.Devices) device.PropertyChanged += OnDeviceChanged;
        Start();
        Update();
    }

    protected override void OnDetachedFromVisualTree(VisualTreeAttachmentEventArgs e)
    {
        Hub.Devices.CollectionChanged -= OnDevicesChanged;
        foreach (var device in Hub.Devices) device.PropertyChanged -= OnDeviceChanged;
        Stop();
        base.OnDetachedFromVisualTree(e);
    }

    private void OnDevicesChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        foreach (Device device in e.OldItems ?? Array.Empty<Device>()) device.PropertyChanged -= OnDeviceChanged;
        foreach (Device device in e.NewItems ?? Array.Empty<Device>()) device.PropertyChanged += OnDeviceChanged;
        UpdateSoon();
    }

    private void OnDeviceChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (Follows((Device)sender!, e.PropertyName)) UpdateSoon();
    }

    protected void UpdateSoon()
    {
        if (_updates) return;
        _updates = true;
        Dispatcher.UIThread.Post(() =>
        {
            _updates = false;
            if (this.IsAttachedToVisualTree()) Update();
        }, DispatcherPriority.Background);
    }
}
