import { Link } from 'react-router';

export function Wordmark() {
  return <Link className="wordmark" to="/" aria-label="TAXIDO, úvodná stránka">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcSet="/branding/taxido-reverse-no-tagline.svg" />
      <img src="/branding/taxido-primary-no-tagline.svg" width="663" height="178" alt="" />
    </picture>
  </Link>;
}
