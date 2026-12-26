package telegram.files;

import org.drinkless.tdlib.TdApi;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Map;

public class TdApiHelpTest {

    @Test
    void getFunctionTest() {
        TdApi.Function<?> function = TdApiHelp.getFunction("GetMe", null);
        Assertions.assertNotNull(function, "function is null");
        Assertions.assertTrue(function instanceof TdApi.GetMe, "function is not GetMe");

        TdApi.SearchChatMessages searchChatMessages = new TdApi.SearchChatMessages();
        searchChatMessages.chatId = 0L;
        searchChatMessages.query = "";
        searchChatMessages.fromMessageId = 0;
        searchChatMessages.offset = 0;
        searchChatMessages.limit = 10;
        searchChatMessages.filter = new TdApi.SearchMessagesFilterEmpty();

        function = TdApiHelp.getFunction("SearchChatMessages",
                Map.of(
                        "chatId", searchChatMessages.chatId,
                        "query", searchChatMessages.query,
                        "fromMessageId", searchChatMessages.fromMessageId,
                        "offset", searchChatMessages.offset,
                        "limit", searchChatMessages.limit,
                        "filter", Map.of("@type", -869395657)
                )
        );
        Assertions.assertNotNull(function, "function is null");
        Assertions.assertEquals(searchChatMessages.chatId, ((TdApi.SearchChatMessages) function).chatId, "function is not equals SearchChatMessages");
        Assertions.assertInstanceOf(TdApi.SearchMessagesFilterEmpty.class, ((TdApi.SearchChatMessages) function).filter, "function is not equals SearchChatMessages");
    }

    @Test
    void selectsHighResolutionPreviewWhenAvailable() {
        TdApi.PhotoSize medium = new TdApi.PhotoSize("m", null, 320, 320, new int[0]);
        TdApi.PhotoSize large = new TdApi.PhotoSize("x", null, 800, 800, new int[0]);

        Assertions.assertEquals(large, TdApiHelp.PhotoHandler.selectPreviewSize(new TdApi.PhotoSize[]{medium, large}));
    }

    @Test
    void fallsBackToMediumPreview() {
        TdApi.PhotoSize small = new TdApi.PhotoSize("s", null, 100, 100, new int[0]);
        TdApi.PhotoSize medium = new TdApi.PhotoSize("m", null, 320, 320, new int[0]);

        Assertions.assertEquals(medium, TdApiHelp.PhotoHandler.selectPreviewSize(new TdApi.PhotoSize[]{small, medium}));
    }

    @Test
    void returnsNoPreferredPreviewWhenOnlyOtherSizesExist() {
        TdApi.PhotoSize small = new TdApi.PhotoSize("s", null, 100, 100, new int[0]);

        Assertions.assertNull(TdApiHelp.PhotoHandler.selectPreviewSize(new TdApi.PhotoSize[]{small}));
    }
}
