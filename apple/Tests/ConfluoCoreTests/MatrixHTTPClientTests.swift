import XCTest
@testable import ConfluoCore

final class MatrixHTTPClientTests: XCTestCase {
    func testNormalizeHomeserverInput() {
        XCTAssertEqual(
            MatrixHTTPClient.normalizeHomeserverInput("matrix.example.org")?.absoluteString,
            "https://matrix.example.org"
        )
        XCTAssertEqual(
            MatrixHTTPClient.normalizeHomeserverInput("  https://chat.example.org/// ")?.absoluteString,
            "https://chat.example.org"
        )
        XCTAssertEqual(
            MatrixHTTPClient.normalizeHomeserverInput("http://localhost:8008/")?.absoluteString,
            "http://localhost:8008"
        )
        XCTAssertNil(MatrixHTTPClient.normalizeHomeserverInput("   "))
        XCTAssertNil(MatrixHTTPClient.normalizeHomeserverInput("ftp://example.org"))
    }

    func testParseWellKnown() throws {
        let json = """
        {
          "m.homeserver": {
            "base_url": "https://synapse.example.org/"
          }
        }
        """
        let data = try XCTUnwrap(json.data(using: .utf8))
        XCTAssertEqual(
            MatrixHTTPClient.parseWellKnown(data)?.absoluteString,
            "https://synapse.example.org"
        )
        XCTAssertNil(MatrixHTTPClient.parseWellKnown(Data("{}".utf8)))
    }

    func testResolveMXCThumbnailURL() throws {
        let base = try XCTUnwrap(URL(string: "https://matrix.example.org"))
        let url = MatrixHTTPClient.resolveMXCThumbnailURL(
            mxcUrl: "mxc://example.org/AbCdEf123",
            homeserverURL: base,
            width: 128,
            height: 128
        )
        XCTAssertEqual(
            url?.absoluteString,
            "https://matrix.example.org/_matrix/media/v3/thumbnail/example.org/AbCdEf123?width=128&height=128&method=crop"
        )
        XCTAssertNil(
            MatrixHTTPClient.resolveMXCThumbnailURL(
                mxcUrl: "https://not-an-mxc.example.org/img.png",
                homeserverURL: base
            )
        )
    }

    func testDecodeSyncResponse() throws {
        let payload = """
        {
          "next_batch": "s42_100",
          "account_data": {
            "events": [
              {
                "type": "m.direct",
                "content": {
                  "@whatsapp_39333111222:example.org": ["!room1:example.org"]
                }
              }
            ]
          },
          "rooms": {
            "join": {
              "!room1:example.org": {
                "summary": {
                  "m.joined_member_count": 2,
                  "m.heroes": ["@whatsapp_39333111222:example.org"]
                },
                "state": {
                  "events": [
                    {
                      "type": "m.room.name",
                      "content": { "name": "Giulia" }
                    },
                    {
                      "type": "m.room.encryption",
                      "content": { "algorithm": "m.megolm.v1.aes-sha2" }
                    },
                    {
                      "type": "m.room.member",
                      "state_key": "@whatsapp_39333111222:example.org",
                      "content": {
                        "membership": "join",
                        "displayname": "Giulia"
                      }
                    }
                  ]
                },
                "account_data": {
                  "events": [
                    {
                      "type": "m.tag",
                      "content": {
                        "tags": {
                          "m.favourite": { "order": 0.5 }
                        }
                      }
                    }
                  ]
                },
                "unread_notifications": {
                  "notification_count": 3
                },
                "timeline": {
                  "prev_batch": "t_prev_1",
                  "events": [
                    {
                      "type": "m.room.message",
                      "event_id": "$ev1",
                      "sender": "@whatsapp_39333111222:example.org",
                      "origin_server_ts": 1700000001000,
                      "content": {
                        "msgtype": "m.text",
                        "body": "Ciao, ci vediamo stasera?"
                      }
                    },
                    {
                      "type": "m.reaction",
                      "event_id": "$react1",
                      "sender": "@me:example.org",
                      "origin_server_ts": 1700000002000,
                      "content": {
                        "m.relates_to": {
                          "rel_type": "m.annotation",
                          "event_id": "$ev1",
                          "key": "👍"
                        }
                      }
                    }
                  ]
                }
              }
            }
          }
        }
        """

        let batch = try MatrixHTTPClient.decodeSyncResponse(Data(payload.utf8), ownUserId: "@me:example.org")
        XCTAssertEqual(batch.nextBatch, "s42_100")
        XCTAssertTrue(batch.directRoomIds.contains("!room1:example.org"))
        XCTAssertEqual(batch.joinedRooms.count, 1)

        let room = try XCTUnwrap(batch.joinedRooms.first)
        XCTAssertEqual(room.roomId, "!room1:example.org")
        XCTAssertEqual(room.name, "Giulia")
        XCTAssertTrue(room.isEncrypted)
        XCTAssertEqual(room.isPinned, true)
        XCTAssertEqual(room.isLowPriority, false)
        XCTAssertEqual(room.unreadCount, 3)
        XCTAssertEqual(room.prevBatch, "t_prev_1")
        XCTAssertEqual(room.timelineMessages.count, 1)
        XCTAssertEqual(room.timelineMessages.first?.body, "Ciao, ci vediamo stasera?")
        XCTAssertEqual(room.reactionEvents.count, 1)
        XCTAssertEqual(room.reactionEvents.first?.emoji, "👍")
    }
}
