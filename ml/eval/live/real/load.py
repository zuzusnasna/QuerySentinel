"""MySQL에 도메인을 만들고 PostgreSQL로 옮긴다.

사용: QS_EVAL_MYSQL=qs-real-mysql QS_EVAL_PG=qs-real-pg QS_EVAL_PG_PORT=5497 python load.py mall forum ride saas
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
sys.path.insert(0, str(Path(__file__).parent.parent))
sys.path.insert(0, str(Path(__file__).parent / "holdout2"))
sys.path.insert(0, str(Path(__file__).parent / "holdout3"))
sys.path.insert(0, str(Path(__file__).parent / "holdout4"))
sys.path.insert(0, str(Path(__file__).parent / "holdout5"))
sys.path.insert(0, str(Path(__file__).parent / "holdout6"))
sys.path.insert(0, str(Path(__file__).parent / "holdout7"))
sys.path.insert(0, str(Path(__file__).parent / "holdout8"))
sys.path.insert(0, str(Path(__file__).parent / "holdout9"))
import db  # noqa: E402
import domains  # noqa: E402
import pg  # noqa: E402
from domains_real import DEV, HOLDOUT  # noqa: E402
from domains_hold2 import HOLDOUT2  # noqa: E402
from domains_hold3 import HOLDOUT3  # noqa: E402
from domains_hold4 import HOLDOUT4  # noqa: E402
from domains_hold5 import HOLDOUT5  # noqa: E402
from domains_hold6 import HOLDOUT6  # noqa: E402
from domains_hold7 import HOLDOUT7  # noqa: E402
from domains_hold8 import HOLDOUT8  # noqa: E402
from domains_hold9 import HOLDOUT9  # noqa: E402
from domains_dev2 import DEV2  # noqa: E402

domains.DOMAINS.update(DEV | HOLDOUT | HOLDOUT2 | HOLDOUT3 | HOLDOUT4 | HOLDOUT5 | HOLDOUT6 | HOLDOUT7 | HOLDOUT8 | HOLDOUT9 | DEV2)
s = db.Session()
if not s.run("SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA='live_seq' AND TABLE_NAME='seq'"):
    db.load(["seq"])
s.close()
for name in sys.argv[1:]:
    db.load([name])
    pg.load([name])
    print("done", name, flush=True)
