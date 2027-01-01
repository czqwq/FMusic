package com.Lilith.FMusic.server.bili.bilibili;

public final class RoomInfo {

    public final long requestedRoomId;
    public final long realRoomId;
    public final int liveStatus;
    public final long anchorUid;

    public RoomInfo(long requestedRoomId, long realRoomId, int liveStatus) {
        this(requestedRoomId, realRoomId, liveStatus, 0L);
    }

    public RoomInfo(long requestedRoomId, long realRoomId, int liveStatus, long anchorUid) {
        this.anchorUid = anchorUid;
        this.requestedRoomId = requestedRoomId;
        this.realRoomId = realRoomId;
        this.liveStatus = liveStatus;
    }
}
