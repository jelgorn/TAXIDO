import Image from "next/image";

export function BrandWordmark({ className = "", alt }: { className?: string; alt: string }) {
  return (
    <span className={`wordmark ${className}`}>
      <Image src="/assets/taxido-wordmark-light.webp" alt={alt} width={923} height={232} unoptimized loading="eager" />
      <Image src="/assets/taxido-wordmark-dark.webp" alt={alt} width={923} height={232} unoptimized loading="eager" />
    </span>
  );
}
