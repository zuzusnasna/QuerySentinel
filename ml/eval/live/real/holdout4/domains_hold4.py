"""네 번째 봉인 세트의 도메인: library(도서관), air(항공 예약), estate(부동산 매물), energy(검침·요금). 규칙을 고치는 쪽은 열지 않는다.

재작성 문제를 늘리려고, 조건에 쓰는 컬럼에는 대부분 인덱스를 미리 걸었다.
"""
from domains_real import at, nullable, pick, rnd, skew, table, uni, word


def day(rows, start="2024-01-01", days=730):
    return f"DATE({at(rows, start, days)})"


LIBRARY = (
    table("readers", 300_000, [
        ("card_no", "VARCHAR(16)", "CONCAT('', 7000000000 + n * 3)"),
        ("full_name", "VARCHAR(40)", f"CONCAT('reader-', {rnd('rn', 80000)})"),
        ("grade", "VARCHAR(8)", pick("rg", ("NORMAL", 940), ("SENIOR", 50), ("STAFF", 10))),
        ("joined_at", "DATETIME", at(300_000, "2018-01-01", 2900)),
    ], ["UNIQUE KEY uk_readers_card (card_no)", "KEY idx_readers_joined (joined_at)"])
    + table("books", 200_000, [
        ("isbn", "VARCHAR(16)", "CONCAT('979', LPAD(n * 7, 10, '0'))"),
        ("title", "VARCHAR(100)", f"CONCAT({word('b1')}, ' ', {word('b2')}, ' volume ', n)"),
        ("publisher_id", "BIGINT", skew("bp", 3000, 2)),
        ("shelf", "VARCHAR(8)", f"CONCAT('S', LPAD({uni('bs', 900)}, 4, '0'))"),
        ("price", "INT", f"{uni('bpr', 500)} * 100"),
        ("published_on", "DATE", day(200_000, "1990-01-01", 13000)),
    ], ["UNIQUE KEY uk_books_isbn (isbn)", "KEY idx_books_publisher (publisher_id)", "KEY idx_books_title (title)", "KEY idx_books_published (published_on)"])
    + table("loans", 3_000_000, [
        ("reader_id", "BIGINT", skew("lr", 300000, 2)),
        ("book_id", "BIGINT", skew("lb", 200000, 2)),
        ("loaned_at", "DATETIME", at(3_000_000)),
        ("due_on", "DATE", f"DATE({at(3_000_000)} + INTERVAL 14 DAY)"),
        ("returned_at", "DATETIME NULL", nullable("lrt", 975, at(3_000_000, "2024-01-09"))),
        ("fine", "INT", f"IF({rnd('lf', 100)} < 4, {uni('lfa', 100)} * 100, 0)"),
    ], ["KEY idx_loans_reader (reader_id, loaned_at)", "KEY idx_loans_book (book_id, loaned_at)", "KEY idx_loans_loaned (loaned_at)", "KEY idx_loans_due (due_on)"])
    + table("holds", 500_000, [
        ("reader_id", "BIGINT", uni("hr", 300000)),
        ("book_id", "BIGINT", skew("hb", 200000, 3)),
        ("state", "VARCHAR(10)", pick("hs", ("FILLED", 900), ("CANCELLED", 70), ("WAITING", 30))),
        ("placed_at", "DATETIME", at(500_000)),
    ], ["KEY idx_holds_book (book_id)", "KEY idx_holds_state (state, placed_at)"])
)

AIR = (
    table("flyers", 400_000, [
        ("ff_no", "VARCHAR(16)", "CONCAT('FF', LPAD(n * 11, 10, '0'))"),
        ("email", "VARCHAR(80)", "CONCAT('flyer',n,'@air.example')"),
        ("tier", "VARCHAR(8)", pick("ft", ("BASIC", 920), ("SILVER", 60), ("GOLD", 18), ("BLACK", 2))),
        ("miles", "INT", f"{skew('fm', 500000, 5)}"),
    ], ["UNIQUE KEY uk_flyers_ff (ff_no)", "UNIQUE KEY uk_flyers_email (email)", "KEY idx_flyers_tier (tier)", "KEY idx_flyers_miles (miles)"])
    + table("flights", 500_000, [
        ("flight_no", "VARCHAR(8)", f"CONCAT('QS', LPAD({uni('fn', 900)}, 4, '0'))"),
        ("origin", "CHAR(3)", f"CONCAT('A', LPAD({uni('fo', 60)}, 2, '0'))"),
        ("dest", "CHAR(3)", f"CONCAT('B', LPAD({uni('fd', 60)}, 2, '0'))"),
        ("departs_at", "DATETIME", at(500_000)),
        ("state", "VARCHAR(10)", pick("fs", ("LANDED", 930), ("CANCELLED", 20), ("SCHEDULED", 47), ("DELAYED", 3))),
    ], ["KEY idx_flights_departs (departs_at)", "KEY idx_flights_no (flight_no, departs_at)", "KEY idx_flights_route (origin, dest, departs_at)"])
    + table("tickets_air", 3_000_000, [
        ("flight_id", "BIGINT", "1 + (n - 1) DIV 6"),
        ("flyer_id", "BIGINT", skew("tf", 400000, 2)),
        ("pnr", "VARCHAR(8)", "UPPER(LEFT(MD5(CONCAT('pnr', n)), 8))"),
        ("seat", "VARCHAR(4)", f"CONCAT({uni('tsr', 40)}, ELT({uni('tsc', 6)},'A','B','C','D','E','F'))"),
        ("fare", "INT", f"{skew('tfa', 3000, 2)} * 1000"),
        ("issued_at", "DATETIME", at(3_000_000, "2023-11-01")),
        ("checked_in_at", "DATETIME NULL", nullable("tci", 920, at(3_000_000, "2024-01-01"))),
    ], ["KEY idx_tickets_air_flight (flight_id)", "KEY idx_tickets_air_flyer (flyer_id, issued_at)", "KEY idx_tickets_air_pnr (pnr)", "KEY idx_tickets_air_issued (issued_at)"])
    + table("bags", 2_000_000, [
        ("ticket_id", "BIGINT", "1 + (n - 1) * 3 DIV 2"),
        ("tag_no", "VARCHAR(14)", "CONCAT('', 100000000000 + n * 17)"),
        ("weight", "INT", uni("bw", 32)),
        ("state", "VARCHAR(8)", pick("bs", ("CLAIMED", 985), ("LOADED", 13), ("LOST", 2))),
    ], ["KEY idx_bags_ticket (ticket_id)", "KEY idx_bags_tag (tag_no)"])
)

ESTATE = (
    table("agents", 20_000, [
        ("agency", "VARCHAR(30)", f"CONCAT('agency-', {uni('ag', 1500)})"),
        ("phone", "VARCHAR(20)", "CONCAT('02-', LPAD(n * 7 % 10000, 4, '0'), '-', LPAD(n % 10000, 4, '0'))"),
    ], ["KEY idx_agents_agency (agency)"])
    + table("listings", 1_200_000, [
        ("agent_id", "BIGINT", skew("la", 20000, 2)),
        ("district", "VARCHAR(8)", f"CONCAT('D', LPAD({uni('ld', 250)}, 3, '0'))"),
        ("deal", "VARCHAR(6)", pick("lde", ("RENT", 550), ("SALE", 300), ("LEASE", 150))),
        ("state", "VARCHAR(8)", pick("ls", ("CLOSED", 850), ("OPEN", 130), ("HIDDEN", 20))),
        ("price", "BIGINT", f"{skew('lp', 5000, 3)} * 100000"),
        ("area_m2", "DECIMAL(6,2)", f"{uni('lm', 20000)} / 100 + 10"),
        ("listed_on", "DATE", day(1_200_000)),
        ("updated_at", "DATETIME", at(1_200_000, "2024-02-01")),
    ], ["KEY idx_listings_agent (agent_id)", "KEY idx_listings_district (district, state, price)", "KEY idx_listings_listed (listed_on)", "KEY idx_listings_updated (updated_at)", "KEY idx_listings_price (price)"])
    + table("views_log", 3_000_000, [
        ("listing_id", "BIGINT", skew("vl", 1200000, 2)),
        ("viewer_id", "BIGINT", uni("vv", 500000)),
        ("source", "VARCHAR(8)", pick("vs", ("APP", 700), ("WEB", 295), ("AD", 5))),
        ("viewed_at", "DATETIME", at(3_000_000)),
    ], ["KEY idx_views_log_listing (listing_id, viewed_at)", "KEY idx_views_log_viewed (viewed_at)", "KEY idx_views_log_viewer (viewer_id)"])
    + table("inquiries", 800_000, [
        ("listing_id", "BIGINT", skew("il", 1200000, 2)),
        ("user_id", "BIGINT", uni("iu", 500000)),
        ("replied_at", "DATETIME NULL", nullable("ir", 930, at(800_000, "2024-01-03"))),
        ("asked_at", "DATETIME", at(800_000)),
    ], ["KEY idx_inquiries_listing (listing_id)", "KEY idx_inquiries_user (user_id)", "KEY idx_inquiries_asked (asked_at)"])
)

ENERGY = (
    table("sites", 100_000, [
        ("contract_no", "VARCHAR(16)", "CONCAT('CT', LPAD(n * 13, 10, '0'))"),
        ("region", "VARCHAR(8)", f"CONCAT('G', LPAD({uni('sr', 180)}, 3, '0'))"),
        ("tariff", "VARCHAR(10)", pick("st", ("HOME", 800), ("SHOP", 170), ("FACTORY", 30))),
        ("opened_on", "DATE", day(100_000, "2015-01-01", 3600)),
    ], ["UNIQUE KEY uk_sites_contract (contract_no)", "KEY idx_sites_region (region)"])
    + table("meters", 130_000, [
        ("site_id", "BIGINT", "1 + (n - 1) % 100000"),
        ("serial", "VARCHAR(16)", "CONCAT('MT', LPAD(n * 3, 10, '0'))"),
        ("kind", "VARCHAR(6)", pick("mk", ("ELEC", 750), ("GAS", 200), ("WATER", 50))),
    ], ["KEY idx_meters_site (site_id)", "UNIQUE KEY uk_meters_serial (serial)"])
    + table("readings", 3_000_000, [
        ("meter_id", "BIGINT", "1 + (n - 1) % 130000"),
        ("read_at", "DATETIME", at(3_000_000)),
        ("kwh", "INT", skew("rk", 5000, 3)),
        ("quality", "VARCHAR(8)", pick("rq", ("OK", 980), ("ESTIMATE", 17), ("ERROR", 3))),
    ], ["KEY idx_readings_meter (meter_id, read_at)", "KEY idx_readings_read (read_at)", "KEY idx_readings_kwh (kwh)"])
    + table("charges", 2_400_000, [
        ("site_id", "BIGINT", "1 + (n - 1) % 100000"),
        ("cycle", "CHAR(6)", f"DATE_FORMAT({at(2_400_000)}, '%Y%m')"),
        ("won", "INT", f"{skew('cw', 3000, 3)} * 100"),
        ("issued_on", "DATE", day(2_400_000)),
        ("settled_at", "DATETIME NULL", nullable("cs", 970, at(2_400_000, "2024-01-20"))),
    ], ["KEY idx_charges_site (site_id, cycle)", "KEY idx_charges_cycle (cycle)", "KEY idx_charges_issued (issued_on)"])
)

HOLDOUT4 = {"library": LIBRARY, "air": AIR, "estate": ESTATE, "energy": ENERGY}

from domains_hold4_fin import FIN  # noqa: E402

HOLDOUT4.update(FIN)
