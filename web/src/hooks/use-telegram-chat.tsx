"use client";
import { useRouter, useSearchParams } from "next/navigation";
import { useToast } from "@/hooks/use-toast";
import { createContext, useContext, useMemo, useState } from "react";
import { type TelegramChat } from "@/lib/types";
import useSWR from "swr";
import { useDebouncedCallback } from "use-debounce";
import { type KeyedMutator } from "swr/_internal";

interface TelegramChatContextType {
  isLoading: boolean;
  reload: KeyedMutator<TelegramChat[]>;
  chatId: string | undefined;
  chat?: TelegramChat;
  chats: TelegramChat[];
  query: string;
  archived: boolean;
  handleChatChange: (chatId: string) => void;
  handleSavedMessages: () => void;
  handleQueryChange: (search: string) => void;
  handleArchivedChange: (archived: boolean) => void;
}

const TelegramChatContext = createContext<TelegramChatContextType | undefined>(
  undefined,
);

interface TelegramChatProviderProps {
  children: React.ReactNode;
}

export const TelegramChatProvider: React.FC<TelegramChatProviderProps> = ({
  children,
}) => {
  const [query, setQuery] = useState("");
  const [archived, setArchived] = useState(false);
  const router = useRouter();
  const { toast } = useToast();
  const searchParams = useSearchParams();
  const accountId = searchParams.get("id") ?? "";
  const chatId = searchParams.get("chatId") ?? "";

  const handleQueryChange = useDebouncedCallback((search: string) => {
    setQuery(search);
  }, 500);

  const params = new URLSearchParams({
    query,
    archived: String(archived),
    chatId,
  });
  const {
    data: chats,
    isLoading,
    mutate,
  } = useSWR<TelegramChat[]>(
    `/telegram/${accountId}/chats?${params.toString()}`,
  );

  const chat = useMemo(
    () =>
      chats?.find((c) => c.id === chatId) ??
      (accountId && chatId === accountId
        ? { id: accountId, name: "Saved Messages", type: "private" as const }
        : undefined),
    [accountId, chatId, chats],
  );

  const handleChatChange = (newChatId: string) => {
    if (newChatId === chatId) {
      return;
    }
    const chat = chats?.find((c) => c.id === newChatId);
    if (!chat) {
      toast({ variant: "error", description: "Failed to switch chat" });
      return;
    }
    router.push(`/accounts?id=${accountId}&chatId=${newChatId}`);
  };

  return (
    <TelegramChatContext.Provider
      value={{
        isLoading,
        reload: mutate,
        chatId,
        chat,
        chats: chats ?? [],
        query,
        archived,
        handleChatChange,
        handleSavedMessages: () => {
          if (accountId && chatId !== accountId) {
            router.push(`/accounts?id=${accountId}&chatId=${accountId}`);
          }
        },
        handleQueryChange: handleQueryChange,
        handleArchivedChange: setArchived,
      }}
    >
      {children}
    </TelegramChatContext.Provider>
  );
};

export function useTelegramChat() {
  const context = useContext(TelegramChatContext);
  if (!context) {
    throw new Error(
      "useTelegramChat must be used within a TelegramChatProvider",
    );
  }
  return context;
}

export function useMaybeTelegramChat() {
  const context = useContext(TelegramChatContext);
  if (!context) {
    return undefined;
  }
  return context;
}
