using System.Collections.Concurrent;
using EcoLink.Core;

namespace EcoLink.Tests;

/// <summary>Devices without a common network, and devices the user has disconnected.</summary>
public sealed class RadioTests : HubTest
{
    /// <summary>One direction of a Bluetooth stream.</summary>
    private sealed class Air : RadioChannel
    {
        private readonly BlockingCollection<byte[]> _bytes = [];

        public void Deliver(RadioLink link) => new Thread(() =>
        {
            foreach (var part in _bytes.GetConsumingEnumerable()) link.Received(part);
            link.Closed();
        })
        { IsBackground = true }.Start();

        public bool Write(byte[] data)
        {
            try
            {
                _bytes.Add(data);
                return true;
            }
            catch (InvalidOperationException)
            {
                return false;
            }
        }

        public void Disconnect() => _bytes.CompleteAdding();
    }

    [Fact]
    public void CallsAndTextMessagesWorkOverBluetoothAlone()
    {
        var (pc, phone) = Pair();
        pc.Dispose();
        phone.Dispose();
        _hubs.Clear();
        // At other ports they cannot find each other over the network.
        pc = Open("Desk", DeviceKind.Pc, FreePort());
        phone = Open("Pocket", DeviceKind.Phone, FreePort(), ["files", "screen", "calls", "sms", "notifications"]);
        var (toPc, toPhone) = (new Air(), new Air());
        var (atPhone, atPc) = (phone.OpenRadio(toPc)!, pc.OpenRadio(toPhone)!);
        toPc.Deliver(atPc);
        toPhone.Deliver(atPhone);
        WaitUntil(() => pc.Devices[0].IsConnected && phone.Devices[0].IsConnected, "connected over Bluetooth");

        var device = pc.Devices[0];
        Assert.Equal("Connected over Bluetooth", device.StatusText);
        Assert.True(device.CanCallPeople && device.CanText);
        Assert.False(device.CanMirror);

        CallInput? asked = null;
        phone.Received += (sender, m) =>
        {
            if (m is FeatureMessage.CallInput(var input)) asked = input;
            if (m is FeatureMessage.SmsSend(var sms)) phone.Send(sender, new FeatureMessage.SmsResult(new SmsResult(sms.SendId, true, "")));
        };
        phone.Send(phone.Devices[0], new FeatureMessage.Calls(new CallsInfo([new CallInfo("a", "5550100", "Anna", "ringing", 0, false, false, [])], false, [], true, "")));
        phone.Send(phone.Devices[0], new FeatureMessage.PhoneBook(new PhoneBookInfo([new ContactInfo("Anna", ["5550100"], "", false, [])], [new RecentCallInfo("Anna", "5550100", 1, "missed", 0, "", "")], [], [], false, false)));
        phone.Send(phone.Devices[0], new FeatureMessage.SmsThreads(new SmsThreads([new SmsThread("t", "Anna", ["5550100"], "Hi!", 1, 1)], [])));
        WaitUntil(() => device is { Calls.Calls.Length: 1, PhoneBook.RecentCalls.Length: 1 } && pc.Messages.Conversations.Count == 1, "calls and messages");
        pc.Call(device, "answer", "a");
        WaitUntil(() => asked is { Action: "answer", CallId: "a" }, "answered");
        var sent = pc.Messages.SendAsync(device, "5550100", "On my way");
        WaitUntil(() => sent.IsCompleted, "text message");
        Assert.Null(sent.Result);
    }

    [Fact]
    public void ADisconnectedDeviceStaysPairedAndAwayAlsoAfterARestart()
    {
        var (pc, phone) = Pair();
        var port = pc.Port;
        pc.SetPaused(pc.Devices[0], true);
        WaitUntil(() => !pc.Devices[0].IsConnected && !phone.Devices[0].IsConnected, "disconnected");
        Assert.Equal(("Disconnected by you", "Connect"), (pc.Devices[0].StatusText, pc.Devices[0].ConnectionAction));

        pc.Dispose();
        _hubs.Remove(pc);
        pc = Open("Desk", DeviceKind.Pc, port);
        Assert.True(Assert.Single(pc.Devices).IsPaused);
        var end = DateTime.UtcNow.AddSeconds(4);
        WaitUntil(() =>
        {
            Assert.False(pc.Devices[0].IsConnected || phone.Devices[0].IsConnected);
            return DateTime.UtcNow > end;
        }, "waiting");

        pc.SetPaused(pc.Devices[0], false);
        WaitUntil(() => pc.Devices[0].IsConnected && phone.Devices[0].IsConnected, "connected again");
        Assert.Equal("Connected", pc.Devices[0].StatusText);
    }
}
