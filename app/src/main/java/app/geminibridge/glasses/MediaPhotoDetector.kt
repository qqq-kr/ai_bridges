package app.geminibridge.glasses

class MediaPhotoDetector {
    private var lastPhotos: Int? = null
    private var lastVideos: Int? = null
    private var lastAudio: Int? = null

    @Synchronized
    fun seed(photos: Int, videos: Int, audio: Int) {
        lastPhotos = photos
        lastVideos = videos
        lastAudio = audio
    }

    @Synchronized
    fun reset() {
        lastPhotos = null
        lastVideos = null
        lastAudio = null
    }

    /**
     * Updates cached media counts and returns true when this 0x01 notify
     * represents a newly taken camera photo.
     */
    @Synchronized
    fun onMediaCount(event: GlassesEvent.MediaCount): Boolean {
        val prevPhotos = lastPhotos
        val prevVideos = lastVideos
        val prevAudio = lastAudio
        lastPhotos = event.photos
        lastVideos = event.videos
        lastAudio = event.audio

        if (prevPhotos == null) {
            return event.photos > 0 && event.flag == 1
        }
        return event.photos > prevPhotos &&
            event.videos == prevVideos &&
            event.audio == prevAudio
    }
}
