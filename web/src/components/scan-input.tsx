"use client";

import { forwardRef, useEffect, useImperativeHandle, useRef, useState } from "react";

/** Short high beep for a good scan, low buzz for an error (design doc 9.6), plus vibration on devices that have it. */
export function feedback(ok: boolean) {
  try {
    const Ctx = window.AudioContext ?? (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    const ctx = new Ctx();
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = ok ? "sine" : "square";
    osc.frequency.value = ok ? 1760 : 220;
    gain.gain.value = 0.08;
    osc.connect(gain).connect(ctx.destination);
    osc.start();
    osc.stop(ctx.currentTime + (ok ? 0.08 : 0.35));
    osc.onended = () => ctx.close();
  } catch {
    // no audio available
  }
  navigator.vibrate?.(ok ? 40 : [120, 60, 120]);
}

export type ScanInputHandle = { focus: () => void };

/**
 * Input for hardware scanners: keeps focus, submits on Enter (scanners send it after the code), clears itself.
 * GS1 scanners may send the FNC1 group separator (ASCII 29); it is kept so the server can split the fields.
 */
export const ScanInput = forwardRef<ScanInputHandle, {
  onScan: (code: string) => void;
  placeholder: string;
  disabled?: boolean;
  state?: "idle" | "ok" | "error";
  autoRefocus?: boolean;
}>(function ScanInput({ onScan, placeholder, disabled, state = "idle", autoRefocus = true }, ref) {
  const input = useRef<HTMLInputElement>(null);
  const [value, setValue] = useState("");
  useImperativeHandle(ref, () => ({ focus: () => input.current?.focus() }));

  useEffect(() => {
    input.current?.focus();
  }, [disabled]);

  const ring = state === "ok" ? "ring-4 ring-emerald-400" : state === "error" ? "ring-4 ring-red-500" : "ring-2 ring-slate-300";
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        const code = value.trim();
        if (code) onScan(code);
        setValue("");
      }}
    >
      <input
        ref={input}
        value={value}
        disabled={disabled}
        onChange={(e) => setValue(e.target.value)}
        onBlur={() => {
          // Give focus back unless the user moved to another field on purpose
          if (autoRefocus) setTimeout(() => {
            const active = document.activeElement;
            if (!active || active === document.body) input.current?.focus();
          }, 150);
        }}
        inputMode="none"
        autoComplete="off"
        spellCheck={false}
        placeholder={placeholder}
        className={`h-14 w-full rounded-lg bg-white px-4 font-mono text-lg outline-none ${ring}`}
      />
    </form>
  );
});
