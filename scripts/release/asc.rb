#!/usr/bin/env ruby
# frozen_string_literal: true

# All App Store Connect calls of scripts/release/asc.sh, through Spaceship::ConnectAPI (fastlane's spaceship).
# One subcommand per run; exactly one JSON object on stdout, everything else (logs) on stderr; the key is read from the
# file path in ASC_KEY_FILE and never printed.
#
#   builds     --version 6.0.N                      -> {"builds":[{"number","state"}]}
#   state      --version 6.0.N                      -> {"state": "<appStoreState>"|null}
#   beta       --build B --group G --whats-new F    -> {"already":bool,"review":"<state>"}
#   production --version V --build B --release-type MANUAL|AFTER_APPROVAL --metadata DIR
#              (--screenshots DIR|--keep-screenshots) --review-info YML --encryption false --third-party-content false
#              --idfa false                         -> {"submitted":true}
#   release    --version 6.0.N                      -> {"released":true}
# Env: ASC_KEY_FILE, ASC_KEY_ID, ASC_ISSUER_ID, ASC_APP_ID (bundle id).
#
# Every method marked "adjust after S1" is a best guess at the Spaceship::ConnectAPI surface; the S1 spike (what works
# from the container, real JSON shapes) corrects it. Nothing here has run against Apple yet.

require 'json'
require 'optparse'
require 'yaml'

def fail!(msg)
  warn "asc.rb: #{msg}"
  exit 1
end

def connect!
  require 'spaceship'
  token = Spaceship::ConnectAPI::Token.create(
    key_id: ENV.fetch('ASC_KEY_ID'), issuer_id: ENV.fetch('ASC_ISSUER_ID'),
    key: File.read(ENV.fetch('ASC_KEY_FILE'))
  )
  Spaceship::ConnectAPI.token = token
  Spaceship::ConnectAPI::App.find(ENV.fetch('ASC_APP_ID')) || fail!("no app #{ENV['ASC_APP_ID']}")
end

# adjust after S1
def builds(app, version)
  list = Spaceship::ConnectAPI::Build.all(app_id: app.id, version: version, sort: '-uploadedDate', includes: 'preReleaseVersion')
  list.map { |b| { number: b.version, state: b.processing_state } }
end

# adjust after S1
def find_version(app, version)
  app.get_app_store_versions(filter: { versionString: version }, includes: 'appStoreVersionSubmission').first
end

# adjust after S1
def beta(app, build_number, group_name, notes_file)
  build = Spaceship::ConnectAPI::Build.all(app_id: app.id, version: nil, build_number: build_number).first || fail!("no build #{build_number}")
  group = app.get_beta_groups.find { |g| g.name == group_name } || fail!("no beta group '#{group_name}'")
  return { already: true, review: 'n/a' } if group.fetch_builds.any? { |b| b.id == build.id }

  notes = File.read(notes_file).strip
  loc = build.get_beta_build_localizations.find { |l| l.locale == 'en-US' }
  loc ? loc.update(attributes: { whatsNew: notes }) : build.create_beta_build_localization(attributes: { locale: 'en-US', whatsNew: notes })
  Spaceship::ConnectAPI.add_beta_groups_to_build(build_id: build.id, beta_group_ids: [group.id])
  begin
    build.post_beta_app_review_submission
  rescue StandardError => e
    warn "beta review submission: #{e.message}" # already submitted or not needed for this group
  end
  { already: false, review: build.get_build_beta_detail&.external_build_state || 'unknown' }
end

# adjust after S1: listing/screenshot upload is delegated to `fastlane deliver` in the real flow (S1 decides); here the
# version, build, release type, review detail and submission answers are set through the API.
def production(app, o)
  ver = find_version(app, o[:version]) || app.create_app_store_version(attributes: { platform: 'IOS', versionString: o[:version] })
  build = Spaceship::ConnectAPI::Build.all(app_id: app.id, version: nil, build_number: o[:build]).first || fail!("no build #{o[:build]}")
  ver.select_build(build_id: build.id)
  ver.update(attributes: { releaseType: o[:release_type] })
  info = YAML.safe_load(File.read(o[:review_info]))
  detail = ver.fetch_app_store_review_detail || ver.create_app_store_review_detail(attributes: {})
  detail.update(attributes: info.transform_keys { |k| k.to_s.gsub(/_(\w)/) { Regexp.last_match(1).upcase } })
  app.update(attributes: { contentRightsDeclaration: o[:third_party] ? 'USES_THIRD_PARTY_CONTENT' : 'DOES_NOT_USE_THIRD_PARTY_CONTENT' })
  submission = Spaceship::ConnectAPI::ReviewSubmission.create(app_id: app.id, platform: 'IOS')
  submission.add_app_store_version_to_review_items(app_store_version_id: ver.id)
  submission.submit_for_review
  { submitted: true }
end

# adjust after S1
def release(app, version)
  ver = find_version(app, version) || fail!("no version #{version}")
  Spaceship::ConnectAPI.post_app_store_version_release_request(app_store_version_id: ver.id)
  { released: true }
end

opts = {}
sub = ARGV.shift
OptionParser.new do |p|
  p.on('--version V') { |v| opts[:version] = v }
  p.on('--build B') { |v| opts[:build] = v }
  p.on('--group G') { |v| opts[:group] = v }
  p.on('--whats-new F') { |v| opts[:notes] = v }
  p.on('--release-type T') { |v| opts[:release_type] = v }
  p.on('--metadata D') { |v| opts[:metadata] = v }
  p.on('--screenshots D') { |v| opts[:screenshots] = v }
  p.on('--keep-screenshots') { opts[:keep_screenshots] = true }
  p.on('--review-info Y') { |v| opts[:review_info] = v }
  p.on('--encryption B') { |v| opts[:encryption] = v == 'true' }
  p.on('--third-party-content B') { |v| opts[:third_party] = v == 'true' }
  p.on('--idfa B') { |v| opts[:idfa] = v == 'true' }
end.parse!(ARGV)

app = connect!
result =
  case sub
  when 'builds' then { builds: builds(app, opts.fetch(:version)) }
  when 'state' then { state: find_version(app, opts.fetch(:version))&.app_store_state }
  when 'beta' then beta(app, opts.fetch(:build), opts.fetch(:group), opts.fetch(:notes))
  when 'production' then production(app, opts)
  when 'release' then release(app, opts.fetch(:version))
  else fail!("unknown subcommand #{sub}")
  end
puts JSON.generate(result)
