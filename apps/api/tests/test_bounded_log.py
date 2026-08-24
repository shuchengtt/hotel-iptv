from iptv_api.services.bounded_log import BoundedLineBuffer


def test_bounded_buffer_keeps_only_newest_complete_lines() -> None:
    buffer = BoundedLineBuffer(max_bytes=14, max_lines=2)

    buffer.append("old")
    buffer.append("middle")
    buffer.append("new")

    assert buffer.text() == "middle\nnew"
    assert len(buffer.text().encode("utf-8")) <= 14


def test_bounded_buffer_enforces_utf8_byte_limit_without_splitting_lines() -> None:
    buffer = BoundedLineBuffer(max_bytes=10, max_lines=100)

    buffer.append("电视")
    buffer.append("直播")

    assert buffer.text() == "直播"
    assert len(buffer.text().encode("utf-8")) <= 10


def test_bounded_buffer_drops_one_line_larger_than_capacity() -> None:
    buffer = BoundedLineBuffer(max_bytes=8, max_lines=100)

    buffer.append("123456789")

    assert buffer.text() == ""


def test_bounded_buffer_redacts_ffmpeg_source_secrets() -> None:
    buffer = BoundedLineBuffer()

    buffer.append(
        "open rtsp://viewer:password@source.example/live?token=query-secret&quality=hd"
    )
    buffer.append("Authorization: Bearer header-secret")
    buffer.append("GET https://source.example/live?access_token=second-secret&foo=bar")

    value = buffer.text()
    assert "viewer" not in value
    assert "password" not in value
    assert "query-secret" not in value
    assert "header-secret" not in value
    assert "second-secret" not in value
    assert "quality=hd" in value
    assert "foo=bar" in value
    assert "********" in value


def test_bounded_buffer_splits_multiline_input_into_complete_lines() -> None:
    buffer = BoundedLineBuffer(max_lines=2)

    buffer.append("one\r\ntwo\nthree")

    assert buffer.text() == "two\nthree"
