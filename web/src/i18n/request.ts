import { cookies, headers } from "next/headers";
import { getRequestConfig } from "next-intl/server";
import { LOCALE_COOKIE, fromAcceptLanguage, isLocale } from "./config";

// Resolution order: NEXT_LOCALE cookie (written from users.locale at login and by the switcher)
// -> browser Accept-Language -> vi
export default getRequestConfig(async () => {
  const cookie = (await cookies()).get(LOCALE_COOKIE)?.value;
  const locale = isLocale(cookie) ? cookie : fromAcceptLanguage((await headers()).get("accept-language"));
  return {
    locale,
    messages: (await import(`../../messages/${locale}.json`)).default,
    timeZone: "Asia/Ho_Chi_Minh",
    formats: {
      dateTime: {
        date: { day: "2-digit", month: locale === "en" ? "short" : "2-digit", year: "numeric" },
        dateTime: { day: "2-digit", month: locale === "en" ? "short" : "2-digit", year: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23" },
      },
      number: { qty: { maximumFractionDigits: 3 } },
    },
    // A missing key shows the key path in dev; CI (npm run i18n:check) keeps both files in sync
    onError(error) {
      if (process.env.NODE_ENV !== "production") console.warn(error.message);
    },
  };
});
