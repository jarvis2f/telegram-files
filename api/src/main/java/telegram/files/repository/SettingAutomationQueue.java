package telegram.files.repository;

import java.util.List;

public record SettingAutomationQueue(List<WaitingDownload> downloads,
                                     List<WaitingThread> threads,
                                     List<String> transfers) {

    public static final SettingAutomationQueue EMPTY = new SettingAutomationQueue(List.of(), List.of(), List.of());

    public record WaitingDownload(long telegramId, long chatId, long messageId, boolean historical) {
    }

    public record WaitingThread(long telegramId, long threadChatId, long messageThreadId,
                                String nextFileType, long nextFromMessageId) {
    }
}
