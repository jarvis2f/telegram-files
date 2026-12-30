"use client";

import { type FormEvent, type ReactNode, useEffect, useState } from "react";
import Image from "next/image";
import { Button } from "@/components/ui/button";
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { getApiUrl } from "@/lib/api";
import { useAdminSession } from "@/hooks/use-admin-session";
import { DotmTriangle2 } from "@/components/ui/dotm-triangle-2";
import ThemeToggleButton from "@/components/theme-toggle-button";
import { LanguageSwitcher } from "@/components/language-switcher";
import { useI18n } from "@/hooks/use-i18n";

export function AdminAuthGate({ children }: { children: ReactNode }) {
  const { t } = useI18n();
  const {
    status,
    session,
    sessionExpired,
    oidcEnabled,
    oidcProviderName,
    login,
    bootstrap,
  } = useAdminSession();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [bootstrapToken, setBootstrapToken] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    const url = new URL(window.location.href);
    if (url.searchParams.get("oidc") !== "error") return;
    setError(
      "Single sign-on could not complete. Try again or use local sign in.",
    );
    url.searchParams.delete("oidc");
    window.history.replaceState(
      window.history.state,
      "",
      `${url.pathname}${url.search}${url.hash}`,
    );
  }, []);

  if (status === "loading") {
    return (
      <main className="grid min-h-screen place-items-center bg-muted/30">
        <div className="flex flex-col items-center gap-3 text-muted-foreground">
          <DotmTriangle2
            size={32}
            dotSize={4}
            speed={1.4}
            opacityBase={0.1}
            opacityMid={0.4}
            opacityPeak={0.95}
            ariaLabel={t("Checking administrator session")}
          />
        </div>
      </main>
    );
  }

  if (status === "authenticated" && session) {
    return children;
  }

  const bootstrapMode = status === "bootstrap";

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      if (bootstrapMode) {
        await bootstrap(bootstrapToken, username, password);
      } else {
        await login(username, password);
      }
      setPassword("");
      setBootstrapToken("");
    } catch (failure) {
      setError(
        failure instanceof Error ? failure.message : "Authentication failed",
      );
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="grid min-h-screen place-items-center bg-muted/30 px-4">
      <Card className="w-full max-w-md">
        <CardHeader>
          <div className="flex flex-wrap items-center justify-end gap-2">
            <LanguageSwitcher />
            <ThemeToggleButton />
          </div>
          <div className="flex justify-center pb-2">
            <Image
              src="/favicon.svg"
              alt={t("Telegram Files logo")}
              width={72}
              height={72}
              priority
            />
          </div>
          <CardTitle className="text-center">
            {bootstrapMode
              ? t("Create the first administrator")
              : t("Administrator sign in")}
          </CardTitle>
          {bootstrapMode && (
            <CardDescription className="text-center">
              {t(
                "Use the one-time code printed by the local API process. The first administrator can be created from loopback or the same private LAN.",
              )}
            </CardDescription>
          )}
        </CardHeader>
        <CardContent>
          <form className="space-y-4" onSubmit={submit}>
            {sessionExpired && (
              <p
                role="alert"
                className="rounded-md border border-amber-300 bg-amber-50 px-3 py-2 text-sm text-amber-900"
              >
                {t("Your session expired or was revoked. Sign in again.")}
              </p>
            )}
            {bootstrapMode && (
              <div className="space-y-2">
                <Label htmlFor="bootstrap-token">
                  {t("One-time bootstrap code")}
                </Label>
                <Input
                  id="bootstrap-token"
                  name="bootstrapToken"
                  autoComplete="off"
                  value={bootstrapToken}
                  onChange={(event) => setBootstrapToken(event.target.value)}
                  required
                />
              </div>
            )}
            <div className="space-y-2">
              <Label htmlFor="admin-username">{t("Username")}</Label>
              <Input
                id="admin-username"
                name="username"
                autoComplete="username"
                minLength={3}
                maxLength={64}
                value={username}
                onChange={(event) => setUsername(event.target.value)}
                required
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="admin-password">{t("Password")}</Label>
              <Input
                id="admin-password"
                name="password"
                type="password"
                autoComplete={
                  bootstrapMode ? "new-password" : "current-password"
                }
                minLength={12}
                maxLength={256}
                value={password}
                onChange={(event) => setPassword(event.target.value)}
                required
              />
            </div>
            {error && (
              <p role="alert" className="text-sm text-destructive">
                {t(error)}
              </p>
            )}
            <Button className="w-full" type="submit" disabled={busy}>
              {busy
                ? t("Please wait…")
                : bootstrapMode
                  ? t("Create administrator")
                  : t("Sign in")}
            </Button>
          </form>
          {!bootstrapMode && oidcEnabled && (
            <div className="mt-4 border-t pt-4">
              <Button
                className="h-auto min-h-9 w-full whitespace-normal text-center [overflow-wrap:anywhere]"
                variant="outline"
                asChild
              >
                <a href={`${getApiUrl()}/auth/oidc/start`}>
                  {oidcProviderName
                    ? t("Continue with {provider}", {
                        provider: oidcProviderName,
                      })
                    : t("Continue with single sign-on")}
                </a>
              </Button>
            </div>
          )}
        </CardContent>
      </Card>
    </main>
  );
}
