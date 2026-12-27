using System.Runtime.InteropServices;

namespace EcoLink.App.Services;

/// <summary>The part of the Windows cloud files interface (cfapi.h) that <see cref="PhoneDrive"/> needs, on 64-bit Windows.</summary>
internal static partial class CloudFiles
{
    public const int NetworkUnavailable = unchecked((int)0xC000CF11), Unsuccessful = unchecked((int)0xC000CF12);
    public const uint FetchData = 0, CancelFetchData = 2, FetchPlaceholders = 3, None = 0xFFFFFFFF;
    public const uint BlockSelfHydration = 8, InSync = 2;
    private const uint TransferData = 0, TransferPlaceholders = 4;

    [StructLayout(LayoutKind.Sequential)]
    public struct Registration
    {
        public uint Type;
        public nint Callback;
    }

    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    public delegate void Callback(in CallbackInfo info, in CallbackParameters parameters);

    [StructLayout(LayoutKind.Sequential)]
    public struct CallbackInfo
    {
        public uint Size;
        public long Connection;
        public nint Context, VolumeGuid, VolumeName;
        public uint VolumeSerial;
        public long RootFileId;
        public nint RootIdentity;
        public uint RootIdentityLength;
        public long FileId, FileSize;
        public nint Identity;
        public uint IdentityLength;
        public nint Path;
        public long Transfer;
        public byte Priority;
        public nint Correlation, Process;
        public long Request;
    }

    [StructLayout(LayoutKind.Explicit)]
    public struct CallbackParameters
    {
        [FieldOffset(0)] public uint Size;
        [FieldOffset(8)] public uint Flags;
        [FieldOffset(16)] public long Offset;
        [FieldOffset(24)] public long Length;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct OperationInfo
    {
        public uint Size, Type;
        public long Connection, Transfer;
        public nint Correlation, Status;
        public long Request;
    }

    /// <summary>For data: buffer, offset and length. For placeholders: total count, array and count.</summary>
    [StructLayout(LayoutKind.Explicit, Size = 40)]
    private struct OperationParameters
    {
        [FieldOffset(0)] public uint Size;
        [FieldOffset(8)] public uint Flags;
        [FieldOffset(12)] public int Status;
        [FieldOffset(16)] public nint Buffer;
        [FieldOffset(16)] public long Total;
        [FieldOffset(24)] public long Offset;
        [FieldOffset(24)] public nint Placeholders;
        [FieldOffset(32)] public long Length;
        [FieldOffset(32)] public uint Count;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct Placeholder
    {
        public nint Name;
        public long Created, Accessed, Written, Changed;
        public uint Attributes;
        public long FileSize;
        public nint Identity;
        public uint IdentityLength, Flags;
        public int Result;
        public long Usn;
    }

    private static OperationInfo Answer(in CallbackInfo info, uint type) => new()
    {
        Size = (uint)Marshal.SizeOf<OperationInfo>(),
        Type = type,
        Connection = info.Connection,
        Transfer = info.Transfer,
        Request = info.Request,
    };

    /// <summary>Gives Windows a part of a file. The offset must be a multiple of 4096.</summary>
    public static unsafe int Send(in CallbackInfo info, byte[] data, long offset)
    {
        fixed (byte* buffer = data)
        {
            return CfExecute(Answer(info, TransferData), new OperationParameters { Size = 40, Buffer = (nint)buffer, Offset = offset, Length = data.Length });
        }
    }

    public static int Fail(in CallbackInfo info, long offset, long length, int status) =>
        CfExecute(Answer(info, TransferData), new OperationParameters { Size = 40, Status = status, Offset = offset, Length = length });

    /// <summary>Without a flag that says otherwise, Windows asks again when the folder is opened the next time.</summary>
    public static unsafe int Send(in CallbackInfo info, Placeholder[] placeholders, int status)
    {
        fixed (Placeholder* first = placeholders)
        {
            return CfExecute(Answer(info, TransferPlaceholders), new OperationParameters
            {
                Size = 40, Status = status, Total = placeholders.Length, Placeholders = (nint)first, Count = (uint)placeholders.Length,
            });
        }
    }

    /// <summary>Whether a file or folder is only a stand-in made by a program like this one.</summary>
    public static bool IsPlaceholder(string path)
    {
        const uint shareAll = 7, openExisting = 3, backup = 0x02000000, openReparsePoint = 0x00200000;
        using var handle = CreateFile(path, 0x80, shareAll, 0, openExisting, backup | openReparsePoint, 0);
        if (handle.IsInvalid) return false;
        var info = new byte[4096 + 64];
        return CfGetPlaceholderInfo(handle, 0, info, (uint)info.Length, out _) >= 0;
    }

    [LibraryImport("cldapi.dll", StringMarshalling = StringMarshalling.Utf16)]
    public static partial int CfConnectSyncRoot(string path, [In] Registration[] callbacks, nint context, uint flags, out long connection);

    [LibraryImport("cldapi.dll")]
    public static partial int CfDisconnectSyncRoot(long connection);

    [LibraryImport("cldapi.dll")]
    private static partial int CfExecute(in OperationInfo info, in OperationParameters parameters);

    [LibraryImport("cldapi.dll")]
    private static partial int CfGetPlaceholderInfo(Microsoft.Win32.SafeHandles.SafeFileHandle file, uint kind, [Out] byte[] info, uint length, out uint returned);

    [LibraryImport("kernel32.dll", EntryPoint = "CreateFileW", StringMarshalling = StringMarshalling.Utf16)]
    private static partial Microsoft.Win32.SafeHandles.SafeFileHandle CreateFile(string path, uint access, uint share, nint security, uint creation, uint flags, nint template);
}
