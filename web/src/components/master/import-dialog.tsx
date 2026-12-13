"use client";

import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button, ErrorText, Modal } from "@/components/ui";
import { api, download, errorText } from "@/lib/api";
import type { ImportResult } from "@/lib/types";

/**
 * Excel import (MD-07): download the template, pick a file, check it (dry run), then import.
 * The server writes nothing while any row has an error, so the user fixes the file and checks again.
 */
export function ImportDialog({ title, endpoint, template, templateName, params = {}, onClose, onDone }: {
  title: string; endpoint: string; template: string; templateName: string; params?: Record<string, string>;
  onClose: () => void; onDone: () => void;
}) {
  const t = useTranslations("master");
  const tc = useTranslations("common");
  const [file, setFile] = useState<File | null>(null);
  const [result, setResult] = useState<ImportResult | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const send = async (dryRun: boolean) => {
    if (!file) return;
    setBusy(true);
    setError(null);
    try {
      const body = new FormData();
      body.append("file", file);
      const res = await api<ImportResult>(`${endpoint}?${new URLSearchParams({ ...params, dryRun: String(dryRun) })}`, { method: "POST", body });
      setResult(res);
      if (res.applied) onDone();
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  };

  const ok = result && result.errors.length === 0;
  return (
    <Modal title={title} onClose={onClose} wide>
      <ol className="mb-4 list-decimal space-y-1 pl-5 text-sm text-slate-600">
        <li>
          {t("importStep1")}{" "}
          <button type="button" className="text-sky-700 underline" onClick={() => download(template, templateName)}>{t("downloadTemplate")}</button>
        </li>
        <li>{t("importStep2")}</li>
        <li>{t("importStep3")}</li>
      </ol>
      <input type="file" accept=".xlsx,.xls" className="mb-4 block text-sm"
             onChange={(e) => { setFile(e.target.files?.[0] ?? null); setResult(null); }} />
      <ErrorText>{error}</ErrorText>

      {result && (
        <div className="mb-4 text-sm">
          {result.applied ? (
            <p className="rounded-md bg-emerald-50 px-3 py-2 text-emerald-800">✓ {t("importDone", { created: result.created, updated: result.updated })}</p>
          ) : ok ? (
            <p className="rounded-md bg-sky-50 px-3 py-2 text-sky-800">{t("importChecked", { rows: result.rows, created: result.created, updated: result.updated })}</p>
          ) : (
            <>
              <p className="mb-2 rounded-md bg-red-50 px-3 py-2 text-red-700">⚠ {t("importErrors", { count: result.errors.length, rows: result.rows })}</p>
              <div className="max-h-64 overflow-y-auto rounded border border-slate-200">
                <table className="w-full text-xs">
                  <thead className="sticky top-0 bg-slate-50 text-left text-slate-500">
                    <tr><th className="px-2 py-1">{t("row")}</th><th className="px-2 py-1">{t("column")}</th><th className="px-2 py-1">{t("problem")}</th></tr>
                  </thead>
                  <tbody>
                    {result.errors.map((e, i) => (
                      <tr key={i} className="border-t border-slate-100">
                        <td className="px-2 py-1 tabular-nums">{e.row}</td>
                        <td className="px-2 py-1 font-mono">{e.column}</td>
                        <td className="px-2 py-1">{e.message}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </>
          )}
        </div>
      )}

      <div className="flex justify-end gap-2">
        <Button onClick={onClose}>{result?.applied ? tc("close") : tc("cancel")}</Button>
        {!result?.applied && <Button disabled={!file || busy} onClick={() => send(true)}>{t("check")}</Button>}
        {!result?.applied && <Button variant="primary" disabled={!file || busy || !ok} onClick={() => send(false)}>{busy ? tc("saving") : t("import")}</Button>}
      </div>
    </Modal>
  );
}
