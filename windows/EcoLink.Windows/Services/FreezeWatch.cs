using System.Diagnostics;
using Microsoft.UI.Dispatching;

namespace EcoLink.App.Services;

/// <summary>Notes in errors.log when the window did not answer, and how much memory the PC had left.</summary>
internal sealed class FreezeWatch
{
    private static readonly TimeSpan Interval = TimeSpan.FromSeconds(2);
    private static readonly TimeSpan Limit = TimeSpan.FromSeconds(5);

    public FreezeWatch(DispatcherQueue dispatcher, Action<Exception> log)
    {
        new Thread(() =>
        {
            using var answered = new AutoResetEvent(false);
            while (dispatcher.TryEnqueue(DispatcherQueuePriority.High, () => answered.Set()))
            {
                var asked = Stopwatch.GetTimestamp();
                if (!answered.WaitOne(Limit))
                {
                    var memory = GC.GetGCMemoryInfo();
                    var used = $"{memory.MemoryLoadBytes >> 20} of {memory.TotalAvailableMemoryBytes >> 20} MB of memory in use";
                    log(new TimeoutException($"The window does not answer. {used}."));
                    answered.WaitOne();
                    log(new TimeoutException($"The window answers again after {Stopwatch.GetElapsedTime(asked).TotalSeconds:0} s."));
                }
                Thread.Sleep(Interval);
            }
        }) { IsBackground = true, Name = "EcoLink freeze watch" }.Start();
    }
}
