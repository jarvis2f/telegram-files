"use client";

import { useRef } from "react";
import { Check, Languages } from "lucide-react";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuGroup,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import {
  Select,
  SelectContent,
  SelectGroup,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { useI18n } from "@/hooks/use-i18n";
import { isLocale, languages } from "@/i18n";
import { cn } from "@/lib/utils";

type LanguageSwitcherProps = {
  className?: string;
  variant?: "icon" | "select";
};

export function LanguageSwitcher({
  className,
  variant = "icon",
}: LanguageSwitcherProps) {
  const { locale, setLocale, t } = useI18n();
  const restoreFocusRef = useRef(false);

  if (variant === "select") {
    return (
      <Select
        value={locale}
        onValueChange={(value) => {
          if (isLocale(value)) setLocale(value);
        }}
      >
        <SelectTrigger
          aria-label={t("Language")}
          className={cn(
            "w-auto min-w-36 shrink-0 gap-2 bg-background transition-colors hover:bg-accent hover:text-accent-foreground",
            className,
          )}
        >
          <div className="flex items-center gap-2">
            <Languages
              className="size-4 shrink-0 text-muted-foreground"
              aria-hidden="true"
            />
            <SelectValue />
          </div>
        </SelectTrigger>
        <SelectContent align="end">
          <SelectGroup>
            {Object.entries(languages).map(([code, name]) => (
              <SelectItem key={code} value={code} lang={code}>
                {name}
              </SelectItem>
            ))}
          </SelectGroup>
        </SelectContent>
      </Select>
    );
  }

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button
          type="button"
          variant="ghost"
          size="icon"
          aria-label={t("Language")}
          title={languages[locale]}
          className={cn(
            "data-[state=open]:bg-accent data-[state=open]:text-accent-foreground",
            className,
          )}
        >
          <Languages aria-hidden="true" />
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent
        align="end"
        className="min-w-36"
        onEscapeKeyDown={() => {
          restoreFocusRef.current = true;
        }}
        onCloseAutoFocus={(event) => {
          if (!restoreFocusRef.current) {
            event.preventDefault();
          }
          restoreFocusRef.current = false;
        }}
      >
        <DropdownMenuGroup>
          {Object.entries(languages).map(([code, name]) => {
            const active = code === locale;
            return (
              <DropdownMenuItem
                key={code}
                lang={code}
                onSelect={() => {
                  if (isLocale(code)) setLocale(code);
                }}
                className={cn(
                  "cursor-pointer justify-between",
                  active && "font-medium",
                )}
              >
                <span>{name}</span>
                <Check
                  className={cn(
                    "size-4 text-primary transition-opacity",
                    active ? "opacity-100" : "opacity-0",
                  )}
                  aria-hidden="true"
                />
              </DropdownMenuItem>
            );
          })}
        </DropdownMenuGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
