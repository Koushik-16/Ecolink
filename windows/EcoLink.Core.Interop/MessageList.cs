using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;

namespace EcoLink.Core;

/// <summary>One SMS conversation of a phone.</summary>
public sealed partial class Conversation(Device device, SmsThread thread) : ObservableObject
{
    public Device Device { get; } = device;
    public string Id { get; } = thread.Id;

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(Title), nameof(LastText), nameof(Time), nameof(Unread), nameof(HasUnread))]
    public partial SmsThread Thread { get; internal set; } = thread;

    public string Title => Thread.Name.Length > 0 ? Thread.Name : string.Join(", ", Thread.Numbers);
    /// <summary>What a screen reader says.</summary>
    public override string ToString() => $"{Title}, {LastText}";
    public string LastText => Thread.LastText.ReplaceLineEndings(" ");
    public int Unread => Thread.AtMs <= SeenAtMs ? 0 : (int)Math.Min(Thread.Unread, 99);
    public bool HasUnread => Unread > 0;

    /// <summary>Android lets only its own messages app mark texts as read, so remember it here.</summary>
    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(Unread), nameof(HasUnread))]
    internal partial long SeenAtMs { get; set; }
    public string Time => Format.Time(Thread.AtMs);
    internal void ShowNewDay() => OnPropertyChanged(nameof(Time));
    /// <summary>Group messages are MMS, which other apps cannot send.</summary>
    public string? Number => Thread.Numbers is [var number] ? number : null;

    /// <summary>Oldest first. Empty until <see cref="MessageList.Load"/> was called.</summary>
    public ObservableCollection<SmsMessage> Messages { get; } = [];

    [ObservableProperty]
    public partial bool HasMore { get; internal set; }

    internal bool IsLoaded { get; set; }
}

/// <summary>
/// SMS of the connected phones. They stay on the phones: here they are only in memory, and
/// messages of a conversation are fetched when the user opens it.
/// </summary>
public sealed class MessageList
{
    private const uint PageSize = 50;
    private static readonly TimeSpan SendTime = TimeSpan.FromSeconds(60);

    private readonly DeviceHub _hub;
    private readonly Dictionary<string, (Device Phone, TaskCompletionSource<string?> Result)> _sending = [];

    internal MessageList(DeviceHub hub)
    {
        _hub = hub;
        hub.Removed += Forget;
        hub.MessageReceived += OnMessage;
        hub.UsesChanged += group =>
        {
            if (group == "sms") foreach (var device in hub.Devices) Forget(device);
        };
        hub.DayChanged += () =>
        {
            foreach (var conversation in Conversations) conversation.ShowNewDay();
        };
    }

    /// <summary>Of all phones, newest first.</summary>
    public ObservableCollection<Conversation> Conversations { get; } = [];
    public int Unread => Conversations.Sum(c => c.Unread);
    public event Action? Changed;

    /// <summary>Gets the latest messages and tells the phone that they are read.</summary>
    public void Load(Conversation conversation)
    {
        Request(conversation, 0);
        conversation.SeenAtMs = conversation.Thread.AtMs;
        Changed?.Invoke();
    }

    public void LoadOlder(Conversation conversation)
    {
        if (conversation.HasMore && conversation.Messages is [var oldest, ..]) Request(conversation, oldest.AtMs);
    }

    private void Request(Conversation conversation, long before)
    {
        conversation.IsLoaded = true;
        _hub.Send(conversation.Device, new FeatureMessage.SmsRequest(
            new SmsRequest(conversation.Id, before, PageSize, MarkRead: before == 0)));
    }

    /// <summary>The user no longer looks at it, so new messages stay unread.</summary>
    public void Close(Conversation conversation) => conversation.IsLoaded = false;

    /// <summary>Returns null when the phone has sent the text, or what went wrong.</summary>
    public async Task<string?> SendAsync(Device phone, string number, string text, string simId = "")
    {
        var id = Guid.NewGuid().ToString("N");
        var result = new TaskCompletionSource<string?>();
        _sending[id] = (phone, result);
        void OnChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
        {
            if (!phone.IsConnected) result.TrySetResult(Unknown(phone));
        }
        phone.PropertyChanged += OnChanged;
        try
        {
            if (!_hub.Send(phone, new FeatureMessage.SmsSend(new SmsSend(id, number, text, simId)))) return $"{phone.Name} is not connected.";
            await Task.WhenAny(result.Task, Task.Delay(SendTime));
            return result.Task.IsCompleted ? result.Task.Result : Unknown(phone);
        }
        finally
        {
            phone.PropertyChanged -= OnChanged;
            _sending.Remove(id);
        }
    }

    /// <summary>Never claim that it failed: sending it again could then deliver it twice.</summary>
    private static string Unknown(Device phone) => $"{phone.Name} did not confirm it. Check there whether the message was sent.";

    private void OnMessage(Device device, FeatureMessage message)
    {
        switch (message)
        {
            case FeatureMessage.SmsThreads(var threads):
                device.TextSims = threads.Sims;
                Update(device, threads.Threads);
                break;
            case FeatureMessage.SmsPage(var page) when Find(device, page.ThreadId) is { } conversation:
                Merge(conversation, page);
                break;
            case FeatureMessage.SmsResult(var result) when _sending.TryGetValue(result.SendId, out var sending) && sending.Phone == device:
                sending.Result.TrySetResult(result.Sent ? null
                    : result.Error.Length > 0 ? result.Error : $"{device.Name} could not send it.");
                break;
        }
    }

    public Conversation? Find(Device device, string id) =>
        Conversations.FirstOrDefault(c => c.Device == device && c.Id == id);

    private void Update(Device device, SmsThread[] threads)
    {
        foreach (var gone in Conversations.Where(c => c.Device == device && threads.All(t => t.Id != c.Id)).ToList())
        {
            Conversations.Remove(gone);
        }
        foreach (var thread in threads)
        {
            if (Find(device, thread.Id) is not { } conversation)
            {
                Conversations.Insert(PlaceFor(thread.AtMs, null), new Conversation(device, thread));
                continue;
            }
            // Arrays make records with the same content unequal, so compare what can change.
            var old = conversation.Thread;
            var isNew = (old.AtMs, old.LastText) != (thread.AtMs, thread.LastText);
            conversation.Thread = thread;
            var from = Conversations.IndexOf(conversation);
            var to = PlaceFor(thread.AtMs, conversation);
            if (from != to) Conversations.Move(from, to);
            if (isNew && conversation.IsLoaded) Load(conversation);
        }
        Changed?.Invoke();
    }

    private int PlaceFor(long atMs, Conversation? self) =>
        Conversations.Where(c => c != self).TakeWhile(c => c.Thread.AtMs >= atMs).Count();

    private static void Merge(Conversation conversation, SmsPage page)
    {
        var messages = conversation.Messages;
        var received = page.Messages.OrderBy(m => m.AtMs).ToList();
        if (page.BeforeMs == 0)
        {
            // Everything newer than the oldest one of this page is in it, unless it was deleted.
            var start = page.HasMore && received.Count > 0 ? received[0].AtMs : long.MinValue;
            foreach (var gone in messages.Where(m => m.AtMs >= start && received.All(r => r.Id != m.Id)).ToList()) messages.Remove(gone);
        }
        if (page.BeforeMs != 0 || messages.Count <= received.Count) conversation.HasMore = page.HasMore;
        foreach (var message in received)
        {
            var old = messages.FirstOrDefault(m => m.Id == message.Id);
            if (old == message) continue;
            if (old is not null) messages.Remove(old);
            messages.Insert(messages.TakeWhile(m => m.AtMs <= message.AtMs).Count(), message);
        }
    }

    private void Forget(Device device)
    {
        foreach (var conversation in Conversations.Where(c => c.Device == device).ToList()) Conversations.Remove(conversation);
        Changed?.Invoke();
    }
}
