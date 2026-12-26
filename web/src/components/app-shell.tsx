"use client";

import React, { useState } from "react";
import Link from "next/link";
import { usePathname, useSearchParams } from "next/navigation";
import {
  ChevronsLeftRightEllipsisIcon,
  Download,
  FolderOpen,
  LayoutDashboard,
  LogOut,
  Menu,
  Network,
  PanelLeftClose,
  PanelLeftOpen,
  UnplugIcon,
  UserCircle2,
  Workflow,
  X,
} from "lucide-react";
import prettyBytes from "pretty-bytes";
import { cn } from "@/lib/utils";
import { useI18n } from "@/hooks/use-i18n";
import { useWebsocket } from "@/hooks/use-websocket";
import { useTelegramAccount } from "@/hooks/use-telegram-account";
import { useSettings } from "@/hooks/use-settings";
import { useAdminSession } from "@/hooks/use-admin-session";
import { useLocalStorage } from "@/hooks/use-local-storage";
import { PlatformTelegramIcon } from "@/components/platform-telegram-icon";
import { LanguageSwitcher } from "@/components/language-switcher";
import ThemeToggleButton from "@/components/theme-toggle-button";
import { SettingsDialog } from "@/components/settings-dialog";
import { TooltipWrapper } from "@/components/ui/tooltip";
import { Button } from "@/components/ui/button";
import { Badge } from "@/components/ui/badge";
import { Avatar, AvatarFallback, AvatarImage } from "@/components/ui/avatar";
import { getApiUrl } from "@/lib/api";

interface AppShellProps {
  title?: React.ReactNode;
  headerLeft?: React.ReactNode;
  headerRight?: React.ReactNode;
  children: React.ReactNode;
  contentClassName?: string;
}

export function AppShell({
  title,
  headerLeft,
  headerRight,
  children,
  contentClassName,
}: AppShellProps) {
  const { t } = useI18n();
  const pathname = usePathname();
  const searchParams = useSearchParams();
  const activeAccountId = searchParams.get("id");
  const [collapsed, setCollapsed] = useLocalStorage<boolean>(
    "tf_sidebar_collapsed",
    false,
  );
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);
  const [loggingOut, setLoggingOut] = useState(false);

  const { getAccounts } = useTelegramAccount();
  const accounts = getAccounts() ?? [];
  const {
    connectionStatus,
    accountDownloadSpeed,
    reconnect,
    telegramConnectionState,
  } = useWebsocket();
  const { settings } = useSettings();
  const { logout } = useAdminSession();

  const navItems = [
    {
      href: "/",
      label: t("Overview"),
      icon: LayoutDashboard,
      active: pathname === "/",
    },
    {
      href: "/files",
      label: t("All Files"),
      icon: FolderOpen,
      active: pathname.startsWith("/files"),
    },
    {
      href: "/automations",
      label: t("Automations"),
      icon: Workflow,
      active: pathname.startsWith("/automations"),
    },
    {
      href: "/share",
      label: t("Sharing"),
      icon: Network,
      active: pathname.startsWith("/share"),
    },
  ];

  const handleLogout = async () => {
    setLoggingOut(true);
    try {
      await logout();
    } finally {
      setLoggingOut(false);
    }
  };

  const renderSidebarContent = (isCompact: boolean, onNavigate?: () => void) => (
    <div className="flex h-full flex-col">
      {/* Brand */}
      <div
        className={cn(
          "flex h-14 shrink-0 items-center border-b border-sidebar-border px-3",
          isCompact ? "justify-center" : "gap-2.5 px-4",
        )}
      >
        <Link
          href="/"
          onClick={onNavigate}
          className="flex min-w-0 items-center gap-2.5 text-sidebar-foreground transition-opacity hover:opacity-85"
          aria-label={t("Home")}
        >
          <PlatformTelegramIcon className="size-6 shrink-0" />
          {!isCompact && (
            <span className="truncate text-sm font-semibold tracking-tight">
              Telegram Files
            </span>
          )}
        </Link>
      </div>

      {/* Primary Nav */}
      <div className="flex-1 overflow-y-auto px-2 py-3">
        {!isCompact && (
          <div className="mb-1.5 px-2 text-[11px] font-medium uppercase tracking-wider text-muted-foreground">
            {t("Navigation")}
          </div>
        )}
        <nav className="flex flex-col gap-0.5">
          {navItems.map((item) => {
            const Icon = item.icon;
            const linkEl = (
              <Link
                key={item.href}
                href={item.href}
                onClick={onNavigate}
                className={cn(
                  "flex items-center rounded-md text-sm font-medium transition-colors",
                  isCompact
                    ? "h-9 w-full justify-center px-0"
                    : "h-9 gap-2.5 px-2.5",
                  item.active
                    ? "bg-sidebar-accent text-sidebar-accent-foreground"
                    : "text-sidebar-foreground/80 hover:bg-muted/70 hover:text-foreground",
                )}
              >
                <Icon className="h-4 w-4 shrink-0" />
                {!isCompact && <span className="truncate">{item.label}</span>}
              </Link>
            );
            return isCompact ? (
              <TooltipWrapper key={item.href} content={item.label} side="right">
                {linkEl}
              </TooltipWrapper>
            ) : (
              linkEl
            );
          })}
        </nav>

        {/* Accounts Quick Switch */}
        {accounts.length > 0 && (
          <div className="mt-5">
            {!isCompact && (
              <div className="mb-1.5 px-2 text-[11px] font-medium uppercase tracking-wider text-muted-foreground">
                {t("Accounts")}
              </div>
            )}
            <div className="flex flex-col gap-0.5">
              {accounts.map((account) => {
                const isSelected =
                  pathname.startsWith("/accounts") &&
                  activeAccountId === account.id;
                const displayName =
                  account.name || account.phoneNumber || account.id;
                const avatarSrc = account.avatar
                  ? `${getApiUrl()}/telegram/${account.id}/avatar`
                  : undefined;

                const statusDotClass = account.sleeping
                  ? "bg-amber-500"
                  : account.status === "active"
                    ? "bg-emerald-500"
                    : "bg-muted-foreground/50";

                const accountLink = (
                  <Link
                    key={account.id}
                    href={`/accounts?id=${account.id}`}
                    onClick={onNavigate}
                    className={cn(
                      "flex items-center rounded-md text-sm transition-colors",
                      isCompact
                        ? "h-9 w-full justify-center px-0"
                        : "h-9 gap-2.5 px-2.5",
                      isSelected
                        ? "bg-sidebar-accent font-medium text-sidebar-accent-foreground"
                        : "text-sidebar-foreground/80 hover:bg-muted/70 hover:text-foreground",
                    )}
                  >
                    <div className="relative shrink-0">
                      <Avatar className="h-5 w-5 border border-border/60">
                        {avatarSrc && <AvatarImage src={avatarSrc} alt={displayName} />}
                        <AvatarFallback className="text-[10px]">
                          <UserCircle2 className="h-3.5 w-3.5" />
                        </AvatarFallback>
                      </Avatar>
                      <span
                        className={cn(
                          "absolute -bottom-0.5 -right-0.5 h-2 w-2 rounded-full ring-2 ring-sidebar",
                          statusDotClass,
                        )}
                        aria-hidden="true"
                      />
                    </div>
                    {!isCompact && (
                      <span className="truncate">{displayName}</span>
                    )}
                  </Link>
                );

                return isCompact ? (
                  <TooltipWrapper
                    key={account.id}
                    content={displayName}
                    side="right"
                  >
                    {accountLink}
                  </TooltipWrapper>
                ) : (
                  accountLink
                );
              })}
            </div>
          </div>
        )}
      </div>

      {/* Bottom Utilities */}
      <div
        className={cn(
          "shrink-0 border-t border-sidebar-border p-2",
          isCompact
            ? "flex flex-col items-center gap-1"
            : "flex items-center justify-between gap-1",
        )}
      >
        <div
          className={cn(
            "flex items-center gap-0.5",
            isCompact && "flex-col",
          )}
        >
          <SettingsDialog />
          <LanguageSwitcher />
          <ThemeToggleButton />
        </div>
        <TooltipWrapper content={t("Log out")} side={isCompact ? "right" : "top"}>
          <Button
            type="button"
            variant="ghost"
            size="icon"
            className="h-8 w-8 text-muted-foreground hover:text-foreground"
            aria-label={t("Log out")}
            disabled={loggingOut}
            onClick={() => void handleLogout()}
          >
            <LogOut className="h-4 w-4" />
          </Button>
        </TooltipWrapper>
      </div>
    </div>
  );

  return (
    <div className="flex min-h-screen w-full bg-background">
      {/* Desktop Sidebar */}
      <aside
        className={cn(
          "sticky top-0 hidden h-screen shrink-0 border-r border-sidebar-border bg-sidebar transition-[width] duration-200 md:block",
          collapsed ? "w-14" : "w-56",
        )}
      >
        {renderSidebarContent(collapsed)}
      </aside>

      {/* Mobile Drawer Overlay */}
      {mobileMenuOpen && (
        <div className="fixed inset-0 z-50 flex md:hidden">
          <div
            className="fixed inset-0 bg-black/50 backdrop-blur-xs"
            onClick={() => setMobileMenuOpen(false)}
            aria-hidden="true"
          />
          <aside className="relative z-10 flex h-full w-64 flex-col border-r border-sidebar-border bg-sidebar shadow-xl">
            <Button
              type="button"
              variant="ghost"
              size="icon"
              aria-label={t("Close")}
              className="absolute right-2 top-3 h-8 w-8"
              onClick={() => setMobileMenuOpen(false)}
            >
              <X className="h-4 w-4" />
            </Button>
            {renderSidebarContent(false, () => setMobileMenuOpen(false))}
          </aside>
        </div>
      )}

      {/* Main Column */}
      <div className="flex min-w-0 flex-1 flex-col">
        {/* Top Bar */}
        <header className="sticky top-0 z-30 flex h-14 shrink-0 items-center justify-between gap-3 border-b border-border bg-background/85 px-4 backdrop-blur-md">
          <div className="flex min-w-0 flex-1 items-center gap-2">
            {/* Mobile menu trigger */}
            <Button
              type="button"
              variant="ghost"
              size="icon"
              className="h-8 w-8 shrink-0 md:hidden"
              aria-label={t("Open navigation")}
              onClick={() => setMobileMenuOpen(true)}
            >
              <Menu className="h-4 w-4" />
            </Button>

            {/* Desktop collapse trigger */}
            <TooltipWrapper
              content={collapsed ? t("Expand sidebar") : t("Collapse sidebar")}
            >
              <Button
                type="button"
                variant="ghost"
                size="icon"
                className="hidden h-8 w-8 shrink-0 text-muted-foreground hover:text-foreground md:inline-flex"
                aria-label={
                  collapsed ? t("Expand sidebar") : t("Collapse sidebar")
                }
                onClick={() => setCollapsed(!collapsed)}
              >
                {collapsed ? (
                  <PanelLeftOpen className="h-4 w-4" />
                ) : (
                  <PanelLeftClose className="h-4 w-4" />
                )}
              </Button>
            </TooltipWrapper>

            {title && (
              <h1 className="truncate text-sm font-semibold text-foreground md:text-base">
                {title}
              </h1>
            )}

            {headerLeft}
          </div>

          <div className="flex shrink-0 items-center gap-2">
            {accountDownloadSpeed !== 0 && (
              <TooltipWrapper content={t("Current account download speed")}>
                <div className="hidden items-center gap-1.5 rounded-full border border-sky-500/25 bg-sky-500/10 px-2.5 py-1 text-xs font-medium text-sky-700 tabular-nums dark:text-sky-300 sm:flex">
                  <Download className="h-3.5 w-3.5 shrink-0" />
                  <span className="text-nowrap">
                    {`${prettyBytes(accountDownloadSpeed, { bits: settings?.speedUnits === "bits" })}/s`}
                  </span>
                </div>
              </TooltipWrapper>
            )}

            {connectionStatus && (
              <TooltipWrapper
                content={
                  connectionStatus === "Open"
                    ? t("Live updates connected")
                    : t("Live updates disconnected — click to reconnect")
                }
              >
                <Badge
                  variant="outline"
                  className={cn(
                    "gap-1.5 rounded-full px-2.5 py-0.5 text-xs font-medium",
                    connectionStatus === "Open"
                      ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300"
                      : "cursor-pointer border-amber-500/30 bg-amber-500/10 text-amber-700 dark:text-amber-300",
                  )}
                  role={connectionStatus !== "Open" ? "button" : undefined}
                  tabIndex={connectionStatus !== "Open" ? 0 : undefined}
                  aria-label={
                    connectionStatus !== "Open"
                      ? t("Reconnect live updates")
                      : undefined
                  }
                  onClick={connectionStatus !== "Open" ? reconnect : undefined}
                  onKeyDown={
                    connectionStatus !== "Open"
                      ? (e) => {
                          if (e.key === "Enter" || e.key === " ") {
                            e.preventDefault();
                            reconnect();
                          }
                        }
                      : undefined
                  }
                >
                  {connectionStatus === "Open" ? (
                    <ChevronsLeftRightEllipsisIcon className="h-3.5 w-3.5" />
                  ) : (
                    <UnplugIcon className="h-3.5 w-3.5" />
                  )}
                  <span className="hidden sm:inline">{t(connectionStatus)}</span>
                </Badge>
              </TooltipWrapper>
            )}

            {telegramConnectionState && telegramConnectionState !== "ready" && (
              <TooltipWrapper content={t("Telegram connection state")}>
                <Badge
                  variant="outline"
                  className="hidden gap-1 rounded-full border-amber-500/30 bg-amber-500/10 px-2.5 py-0.5 text-xs text-amber-700 dark:text-amber-300 sm:inline-flex"
                >
                  <UnplugIcon className="h-3.5 w-3.5" />
                  Telegram: {t(telegramConnectionState)}
                </Badge>
              </TooltipWrapper>
            )}

            {headerRight}
          </div>
        </header>

        {/* Page Content */}
        <main className={cn("min-w-0 flex-1 p-4 md:p-6", contentClassName)}>
          {children}
        </main>
      </div>
    </div>
  );
}
