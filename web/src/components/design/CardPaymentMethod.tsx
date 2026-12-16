import Image from "next/image";

export function CardPaymentMethod({ descriptionId }: { descriptionId?: string }) {
  return <span className="card-payment-method">
    <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true"><rect x="2.75" y="5" width="18.5" height="14" rx="2" /><path d="M3 10h18M6 15h4" /></svg>
    <span><b>Platba kartou</b><small id={descriptionId}>{descriptionId ? "Bezpečná platba cez GoPay" : "Cez GoPay"}</small></span>
    <Image src="/assets/gopay-logo.svg" width={68} height={16} alt="GoPay" />
  </span>;
}
