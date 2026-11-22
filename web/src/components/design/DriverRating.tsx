export function DriverRating() {
  return (
    <>
      <div className="driver-rating">
        <svg className="rating-star" viewBox="0 0 24 24" aria-hidden="true">
          <path d="m12 2.8 2.8 5.7 6.3.9-4.6 4.4 1.1 6.3-5.6-3-5.6 3 1.1-6.3L2.9 9.4l6.3-.9L12 2.8Z" />
        </svg>
        <b>4,9</b>
        <span className="rating-scale">/ 5</span>
        <span className="rating-count">(100 hodnotení)</span>
      </div>
      <small className="rating-disclaimer">Ukážkový profil</small>
    </>
  );
}
