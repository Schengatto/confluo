using Confluo.Core.Matrix;
using Confluo.Core.Models;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class MatrixHttpClientTests
{
    [Theory]
    [InlineData("matrix.example.org", "https://matrix.example.org")]
    [InlineData("https://matrix.example.org/", "https://matrix.example.org")]
    [InlineData("http://localhost:8008/", "http://localhost:8008")]
    public void NormalizeHomeserverInput_ReturnsCanonicalBaseUrl(string input, string expected)
    {
        Assert.Equal(expected, MatrixHttpClient.NormalizeHomeserverInput(input));
    }

    [Fact]
    public void NormalizeHomeserverInput_RejectsEmptyOrInvalid()
    {
        Assert.Throws<ArgumentException>(() => MatrixHttpClient.NormalizeHomeserverInput("   "));
        Assert.Throws<ArgumentException>(() => MatrixHttpClient.NormalizeHomeserverInput("ftp://example.org"));
    }

    [Fact]
    public void ResolveMxcHttpUrl_BuildsDownloadAndThumbnailUrls()
    {
        var download = MatrixHttpClient.ResolveMxcHttpUrl("https://matrix.example.org", "mxc://example.org/abc123");
        var thumb = MatrixHttpClient.ResolveMxcHttpUrl("https://matrix.example.org", "mxc://example.org/abc123", 64, 64);

        Assert.Equal("https://matrix.example.org/_matrix/media/v3/download/example.org/abc123", download);
        Assert.Equal("https://matrix.example.org/_matrix/media/v3/thumbnail/example.org/abc123?width=64&height=64&method=crop", thumb);
        Assert.Null(MatrixHttpClient.ResolveMxcHttpUrl("https://matrix.example.org", "https://not-mxc.example.org/x"));
    }

    [Fact]
    public void ParseSyncResponse_ParsesRoomsTagsTimelineEditsAndReactions()
    {
        const string syncJson = """
        {
          "next_batch": "s100_200",
          "account_data": {
            "events": [
              {
                "type": "m.direct",
                "content": {
                  "@whatsapp_39333:example.org": ["!wa1:example.org"]
                }
              }
            ]
          },
          "rooms": {
            "join": {
              "!wa1:example.org": {
                "summary": {
                  "m.heroes": ["@whatsapp_39333:example.org"],
                  "m.joined_member_count": 2
                },
                "unread_notifications": {
                  "notification_count": 3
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
                "ephemeral": {
                  "events": [
                    {
                      "type": "m.typing",
                      "content": {
                        "user_ids": ["@whatsapp_39333:example.org"]
                      }
                    }
                  ]
                },
                "state": {
                  "events": [
                    {
                      "type": "m.room.member",
                      "state_key": "@whatsapp_39333:example.org",
                      "content": {
                        "membership": "join",
                        "displayname": "Giulia"
                      }
                    },
                    {
                      "type": "m.room.encryption",
                      "content": { "algorithm": "m.megolm.v1.aes-sha2" }
                    }
                  ]
                },
                "timeline": {
                  "prev_batch": "t_prev_1",
                  "events": [
                    {
                      "event_id": "$ev1",
                      "type": "m.room.message",
                      "sender": "@whatsapp_39333:example.org",
                      "origin_server_ts": 1733850000000,
                      "content": {
                        "msgtype": "m.text",
                        "body": "Ciao!"
                      }
                    },
                    {
                      "event_id": "$ev2",
                      "type": "m.room.message",
                      "sender": "@whatsapp_39333:example.org",
                      "origin_server_ts": 1733850005000,
                      "content": {
                        "msgtype": "m.text",
                        "body": "* Ciao! Come va?",
                        "m.new_content": {
                          "msgtype": "m.text",
                          "body": "Ciao! Come va?"
                        },
                        "m.relates_to": {
                          "rel_type": "m.replace",
                          "event_id": "$ev1"
                        }
                      }
                    },
                    {
                      "event_id": "$ev3",
                      "type": "m.reaction",
                      "sender": "@me:example.org",
                      "origin_server_ts": 1733850010000,
                      "content": {
                        "m.relates_to": {
                          "rel_type": "m.annotation",
                          "event_id": "$ev1",
                          "key": "❤️"
                        }
                      }
                    }
                  ]
                }
              }
            },
            "invite": {
              "!inv1:example.org": {}
            },
            "leave": {
              "!left1:example.org": {}
            }
          }
        }
        """;

        var result = MatrixHttpClient.ParseSyncResponse(
            syncJson,
            "@me:example.org",
            "example.org",
            mxc => MatrixHttpClient.ResolveMxcHttpUrl("https://matrix.example.org", mxc));

        Assert.Equal("s100_200", result.NextBatch);
        Assert.Single(result.JoinedRooms);
        Assert.Equal(new[] { "!inv1:example.org" }, result.InvitedRoomIds);
        Assert.Equal(new[] { "!left1:example.org" }, result.LeftRoomIds);

        var room = result.JoinedRooms[0];
        Assert.Equal("!wa1:example.org", room.Summary.Id);
        Assert.Equal("Giulia", room.Summary.DisplayName);
        Assert.Equal(BridgeNetwork.WhatsApp, room.Summary.Network);
        Assert.True(room.Summary.IsPinned);
        Assert.True(room.Summary.IsEncrypted);
        Assert.True(room.Summary.IsDirect);
        Assert.Equal(3, room.Summary.UnreadCount);
        Assert.Equal("t_prev_1", room.PrevBatchToken);
        Assert.Equal(new[] { "Giulia" }, room.TypingUserIds);

        Assert.Single(room.TimelineMessages);
        var msg = room.TimelineMessages[0];
        Assert.Equal("$ev1", msg.EventId);
        Assert.Equal("Ciao! Come va?", msg.Body);
        Assert.True(msg.IsEdited);
        Assert.Single(msg.SafeReactions);
        Assert.Equal("❤️", msg.SafeReactions[0].Emoji);
        Assert.True(msg.SafeReactions[0].ReactedByMe);
    }
}
