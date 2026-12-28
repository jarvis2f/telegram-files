package telegram.files;

import org.drinkless.tdlib.TdApi;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

class TelegramChatsTest {
    private final TelegramChats chats = new TelegramChats(new ScriptedTelegramGateway(
            _ -> fail("Searching cached titles should not call Telegram")));

    private TdApi.Chat add(long id, String title, TdApi.ChatList list) {
        var position = new TdApi.ChatPosition();
        position.list = list;
        position.order = id;
        var chat = new TdApi.Chat();
        chat.id = id;
        chat.title = title;
        chat.positions = new TdApi.ChatPosition[]{position};
        chats.onChatUpdated(new TdApi.UpdateNewChat(chat));
        return chat;
    }

    private List<Long> search(Long active, String query, int limit, boolean archived) {
        return chats.getChatList(active, query, limit, archived).stream().map(chat -> chat.id).toList();
    }

    @Test void matchesMixedCaseTitlesBeforeApplyingTheLimit() {
        var main = add(1, "Café R&D #1", new TdApi.ChatListMain());
        var other = add(2, "Other", new TdApi.ChatListMain());
        var archived = add(3, "Café R&D #2", new TdApi.ChatListArchive());

        assertEquals(List.of(main.id), search(null, "CAFÉ r&d", 1, false));
        assertEquals(List.of(archived.id), search(null, "café", 1, true));
        assertEquals(List.of(other.id, main.id), search(null, " ", 2, false));
        assertEquals(List.of(other.id, main.id), search(other.id, "R&D", 1, false));
    }
}
