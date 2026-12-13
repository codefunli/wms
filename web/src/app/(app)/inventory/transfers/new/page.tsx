"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { TransferForm } from "@/components/inventory/transfer-form";

export default function NewTransferPage() {
  const t = useTranslations("transfer");
  return (
    <div>
      <nav className="mb-2 text-sm text-slate-500"><Link href="/inventory/transfers" className="hover:underline">{t("title")}</Link> / {t("new")}</nav>
      <h1 className="mb-4 text-2xl font-semibold">{t("new")}</h1>
      <TransferForm />
    </div>
  );
}
