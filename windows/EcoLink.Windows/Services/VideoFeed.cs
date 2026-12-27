using System.Diagnostics;
using System.Runtime.InteropServices.WindowsRuntime;
using EcoLink.Core;
using Windows.Media.Core;

namespace EcoLink.App.Services;

/// <summary>Hands the frames of a live video stream to the Windows decoder.</summary>
public sealed class VideoFeed : IDisposable
{
    /// <summary>The decoder is this many frames behind: jump to the next key frame.</summary>
    private const int MaxWaiting = 20;

    private readonly MediaReceiver _stream;
    private readonly string _codec;
    private readonly MediaStreamSource _source;
    private readonly Action _askForKeyFrame;
    private readonly Lock _lock = new();
    /// <summary>How long before it is shown a frame goes to the player. Later ones are skipped by it.</summary>
    private static readonly TimeSpan Lead = TimeSpan.FromMilliseconds(60);
    private static readonly TimeSpan MinLead = TimeSpan.FromMilliseconds(20);
    private static readonly TimeSpan MaxLead = TimeSpan.FromMilliseconds(120);

    private readonly Queue<(MediaFrame Frame, TimeSpan Arrived)> _frames = new();
    private readonly Stopwatch _clock = Stopwatch.StartNew();
    /// <summary>From the arrival clock to the player's clock.</summary>
    private TimeSpan _offset;
    private TimeSpan _last = TimeSpan.FromTicks(-1);
    private MediaStreamSourceSampleRequest? _request;
    private MediaStreamSourceSampleRequestDeferral? _deferral;
    private bool _needsKey = true;
    private bool _ended;
    /// <summary>The reading thread has released the stream.</summary>
    private bool _released;

    public VideoFeed(MediaReceiver stream, StreamInfo info, Action askForKeyFrame)
    {
        _stream = stream;
        _askForKeyFrame = askForKeyFrame;
        _codec = info.Codec;
        _source = new MediaStreamSource(new VideoStreamDescriptor(VideoFormats.Describe(_codec, info.Width, info.Height))) { BufferTime = TimeSpan.Zero, IsLive = true };
        _source.Starting += (_, e) => e.Request.SetActualStartPosition(TimeSpan.Zero);
        _source.SampleRequested += (_, e) => OnRequested(e.Request);
        Source = MediaSource.CreateFromMediaStreamSource(_source);
        new Thread(Read) { IsBackground = true, Name = "EcoLink video" }.Start();
    }

    public MediaSource Source { get; }

    /// <summary>Where the player is now. Set it before the player starts.</summary>
    public Func<TimeSpan> Position { get; set; } = () => TimeSpan.Zero;

    public void Dispose()
    {
        lock (_lock)
        {
            // Nothing may use the player any more after this.
            _frames.Clear();
            _ended = true;
            if (!_released) _stream.Stop();
        }
        End();
        Source.Dispose();
    }

    private void Read()
    {
        try
        {
            while (_stream.Next() is { } frame)
            {
                var ask = false;
                lock (_lock)
                {
                    if (_ended) break;
                    if (_frames.Count >= MaxWaiting)
                    {
                        _frames.Clear();
                        _needsKey = true;
                        ask = true;
                    }
                    if (frame.Key) _needsKey = false;
                    if (_needsKey)
                    {
                        if (ask) _askForKeyFrame();
                        continue;
                    }
                    _frames.Enqueue((frame, _clock.Elapsed));
                    Answer();
                }
            }
        }
        finally
        {
            End();
            lock (_lock)
            {
                _released = true;
                _stream.Dispose();
            }
        }
    }

    private void OnRequested(MediaStreamSourceSampleRequest request)
    {
        lock (_lock)
        {
            _request = request;
            _deferral = request.GetDeferral();
            Answer();
        }
    }

    /// <summary>Needs the lock. A request without a frame waits for the next one.</summary>
    private void Answer()
    {
        if (_request is null || (_frames.Count == 0 && !_ended)) return;
        if (_frames.TryDequeue(out var next))
        {
            var sample = MediaStreamSample.CreateFromBuffer(VideoFormats.Clean(_codec, next.Frame.Data).AsBuffer(), TimeOf(next.Arrived));
            sample.KeyFrame = next.Frame.Key;
            _request.Sample = sample;
        }
        // Without a sample, the decoder knows that the stream has ended.
        _deferral!.Complete();
        (_request, _deferral) = (null, null);
    }

    /// <summary>
    /// Frames keep the rhythm in which they arrived, a little ahead of the player. Without the
    /// correction, the time the player needs to start would stay as a delay for good.
    /// </summary>
    private TimeSpan TimeOf(TimeSpan arrived)
    {
        var lead = arrived + _offset - Position();
        if (lead < MinLead || lead > MaxLead) _offset += Lead - lead;
        var time = arrived + _offset;
        return _last = time > _last ? time : _last + TimeSpan.FromMilliseconds(1);
    }

    private void End()
    {
        lock (_lock)
        {
            _ended = true;
            Answer();
        }
    }
}
