// The public support mailbox, confirmed by the operator.
export const SUPPORT_EMAIL = "satan.sebast@gmail.com";

export function supportMail(subject: string, body?: string) {
  return `mailto:${SUPPORT_EMAIL}?subject=${encodeURIComponent(subject)}` + (body ? `&body=${encodeURIComponent(body)}` : "");
}

export const bugReportMail = supportMail(
  "TAXIDO – nahlásenie problému",
  "Čo sa stalo:\n\nČo ste čakali:\n\nNa ktorej stránke:\n\nZariadenie a prehliadač:\n\nNeposielajte heslá ani údaje platobnej karty.",
);
