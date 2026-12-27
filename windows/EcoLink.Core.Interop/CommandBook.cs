using System.Text.Json;

namespace EcoLink.Core;

/// <summary>Something the user lets other devices start on this PC.</summary>
/// <param name="Kind">lock, sleep, hibernate, restart, shut_down, run or link.</param>
/// <param name="Target">A program, file or folder for run, a web address for link.</param>
public sealed record PcCommand(string Id, string Name, string Kind, string Target = "", string Arguments = "", bool Confirm = false)
{
    /// <summary>What a screen reader says.</summary>
    public override string ToString() => Name;
    public string Detail => Kind is "run" or "link" ? $"{Target} {Arguments}".Trim() : "";
    public bool IsOwn => Kind is "run" or "link";
}

/// <summary>
/// The commands of this PC. Other devices get only their names; what they start is known here alone, so that no
/// device can make this PC run something else.
/// </summary>
public sealed class CommandBook
{
    private const string Setting = "commands";
    private static readonly PcCommand[] AtFirst =
    [
        new("lock", "Lock", "lock"),
        new("sleep", "Sleep", "sleep"),
        new("restart", "Restart", "restart", Confirm: true),
        new("shut_down", "Shut down", "shut_down", Confirm: true),
    ];

    private readonly DeviceHub _hub;

    internal CommandBook(DeviceHub hub)
    {
        _hub = hub;
        Items = JsonSerializer.Deserialize<List<PcCommand>>(hub.GetSetting(Setting) ?? "null") ?? AtFirst.ToList();
        hub.Connected += Send;
        hub.MessageReceived += OnMessage;
    }

    public IReadOnlyList<PcCommand> Items { get; private set; }
    public event Action? Changed;

    /// <summary>A device that is allowed to starts a command.</summary>
    public event Action<Device, PcCommand>? Started;

    public void Save(PcCommand command)
    {
        var known = Items.Any(c => c.Id == command.Id);
        Set(known ? Items.Select(c => c.Id == command.Id ? command : c) : Items.Append(command));
    }

    public void Remove(PcCommand command) => Set(Items.Where(c => c.Id != command.Id));

    private void Set(IEnumerable<PcCommand> items)
    {
        Items = items.ToList();
        _hub.SetSetting(Setting, JsonSerializer.Serialize(Items));
        foreach (var device in _hub.Devices.Where(d => d.IsConnected)) Send(device);
        Changed?.Invoke();
    }

    /// <summary>Only a PC has the feature, and only its window can ask the user.</summary>
    private void Send(Device device)
    {
        if (!_hub.Offers("commands")) return;
        var commands = Items.Select(c => new CommandInfo(c.Id, c.Name, c.Kind, c.Confirm)).ToArray();
        _hub.Send(device, new FeatureMessage.CommandList(new CommandList(commands)));
    }

    private void OnMessage(Device device, FeatureMessage message)
    {
        if (message is not FeatureMessage.RunCommand(var id) || Items.FirstOrDefault(c => c.Id == id) is not { } command) return;
        if (!_hub.Offers("commands") || !_hub.IsAllowedOrAsk(device, DevicePermission.Commands)) return;
        _hub.Log("command", device, command.Name);
        Started?.Invoke(device, command);
    }
}
