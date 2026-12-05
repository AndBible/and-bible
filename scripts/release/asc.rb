#!/usr/bin/env ruby
# frozen_string_literal: true

# All App Store Connect calls of scripts/release/asc.sh, through Spaceship::ConnectAPI (fastlane's spaceship).
# One subcommand per run; exactly one JSON object on stdout, everything else (logs) on stderr; the key is read from the
# file path in ASC_KEY_FILE and never printed.
#
#   builds     --version 6.0.N                      -> {"builds":[{"number","state"}]}   (newest first)
#   state      --version 6.0.N                      -> {"state": "<appStoreState>"|null}
#   beta       --build B --group G --whats-new F    -> {"already":bool,"review":"<state>"}
#   production --version V --build B --release-type MANUAL|AFTER_APPROVAL --metadata DIR
#              (--screenshots DIR|--keep-screenshots) --review-info YML --encryption false --third-party-content false
#              --idfa false                         -> {"submitted":true}
#   release    --version 6.0.N                      -> {"released":true}
# Env: ASC_KEY_FILE, ASC_KEY_ID, ASC_ISSUER_ID, ASC_APP_ID (bundle id org.andbible.ios; numeric app id 6774904527).
#
# Method names follow the S1 spike (s1-s2-results.md). Exact appStoreState strings used by asc.sh: WAITING_FOR_REVIEW,
# IN_REVIEW, PENDING_DEVELOPER_RELEASE. Listing/screenshot upload (upload_listing) is unverified until the first real run.

require 'json'
require 'optparse'
require 'yaml'

def fail!(msg)
  warn "asc.rb: #{msg}"
  exit 1
end

def connect!
  require 'spaceship'
  Spaceship::ConnectAPI.token = Spaceship::ConnectAPI::Token.create(
    key_id: ENV.fetch('ASC_KEY_ID'), issuer_id: ENV.fetch('ASC_ISSUER_ID'),
    key: File.read(ENV.fetch('ASC_KEY_FILE'))
  )
  Spaceship::ConnectAPI::App.find(ENV.fetch('ASC_APP_ID')) || fail!("no app #{ENV['ASC_APP_ID']}")
end

# Exact version "6.0.<n>" (a "6.0" filter returns nothing), newest upload first.
def build_list(app, version)
  Spaceship::ConnectAPI::Build.all(app_id: app.id, version: version, sort: '-uploadedDate')
end

def find_build(app, version, number)
  build_list(app, version).find { |b| b.version == number } || fail!("no build #{number} of #{version}")
end

def builds(app, version)
  build_list(app, version).map { |b| { number: b.version, state: b.processing_state } }
end

def find_version(app, version)
  app.get_app_store_versions(filter: { versionString: version }).first
end

def beta(app, build_number, group_name, notes_file)
  build = Spaceship::ConnectAPI::Build.all(app_id: app.id, version: nil, sort: '-uploadedDate').find { |b| b.version == build_number } ||
          fail!("no build #{build_number}")
  group = app.get_beta_groups.find { |g| g.name == group_name } || fail!("no beta group '#{group_name}'")
  return { already: true, review: 'n/a' } if group.fetch_builds.any? { |b| b.id == build.id }

  notes = File.read(notes_file).strip
  loc = build.get_beta_build_localizations.find { |l| l.locale == 'en-US' }
  if loc
    Spaceship::ConnectAPI.patch_beta_build_localizations(beta_build_localization_id: loc.id, attributes: { whatsNew: notes })
  else
    Spaceship::ConnectAPI.post_beta_build_localizations(build_id: build.id, locale: 'en-US', whats_new: notes)
  end
  build.add_beta_groups(beta_groups: [group])
  begin
    build.post_beta_app_review_submission
  rescue StandardError => e
    warn "beta review submission: #{e.message}" # already submitted or not needed for this group
  end
  { already: false, review: build.get_build_beta_detail&.external_build_state || 'unknown' }
end

# UNVERIFIED until the first real run (watch egress denials for the screenshot upload hosts).
# Per locale folder in <metadata> (fastlane layout): name.txt, subtitle.txt (app info localization), description.txt,
# keywords.txt, promotional_text.txt, release_notes.txt, support_url.txt, marketing_url.txt (version localization).
# <screenshots>/<locale>/<DISPLAY_TYPE>/*.png|jpg -> one screenshot set per display type, replacing existing sets' shots.
VERSION_FILES = {
  'description.txt' => :description, 'keywords.txt' => :keywords, 'promotional_text.txt' => :promotionalText,
  'release_notes.txt' => :whatsNew, 'support_url.txt' => :supportUrl, 'marketing_url.txt' => :marketingUrl
}.freeze

def upload_listing(ver, metadata_dir, screenshots_dir)
  locs = ver.get_app_store_version_localizations
  Dir.children(metadata_dir).sort.select { |d| File.directory?(File.join(metadata_dir, d)) }.each do |locale|
    attrs = {}
    VERSION_FILES.each do |file, attr|
      path = File.join(metadata_dir, locale, file)
      attrs[attr] = File.read(path).strip if File.file?(path)
    end
    next if attrs.empty?

    loc = locs.find { |l| l.locale == locale }
    if loc
      loc.update(attributes: attrs)
    else
      loc = ver.create_app_store_version_localization(attributes: attrs.merge(locale: locale))
    end
    upload_screenshots(loc, File.join(screenshots_dir, locale)) if screenshots_dir
  end
end

def upload_screenshots(loc, dir)
  return unless File.directory?(dir)

  sets = loc.get_app_screenshot_sets
  Dir.children(dir).sort.each do |display_type|
    files = Dir.glob(File.join(dir, display_type, '*.{png,jpg,jpeg}')).sort
    next if files.empty?

    set = sets.find { |s| s.screenshot_display_type == display_type } ||
          loc.create_app_screenshot_set(attributes: { screenshotDisplayType: display_type })
    set.app_screenshots.each(&:delete!)
    files.each { |f| set.upload_screenshot(path: f, wait_for_processing: true) }
  end
end

def production(app, o)
  ver = find_version(app, o[:version]) ||
        Spaceship::ConnectAPI.post_app_store_version(app_id: app.id, attributes: { platform: 'IOS', versionString: o[:version] }).first
  upload_listing(ver, o[:metadata], o[:keep_screenshots] ? nil : o[:screenshots])
  build = Spaceship::ConnectAPI::Build.all(app_id: app.id, version: nil, sort: '-uploadedDate').find { |b| b.version == o[:build] } ||
          fail!("no build #{o[:build]}")
  ver.select_build(build_id: build.id)
  ver.update(attributes: { releaseType: o[:release_type] })
  info = YAML.safe_load(File.read(o[:review_info]))
  detail = ver.fetch_app_store_review_detail
  attrs = info.transform_keys { |k| k.to_s.gsub(/_(\w)/) { Regexp.last_match(1).upcase } }
  detail ? detail.update(attributes: attrs) : ver.create_app_store_review_detail(attributes: attrs)
  # Answers: export compliance (o[:encryption]) is ITSAppUsesNonExemptEncryption in Info.plist, already false in the build.
  app.update(attributes: { contentRightsDeclaration: o[:third_party] ? 'USES_THIRD_PARTY_CONTENT' : 'DOES_NOT_USE_THIRD_PARTY_CONTENT' })
  warn 'IDFA: none' unless o[:idfa]
  submission = app.create_review_submission(platform: 'IOS')
  submission.add_app_store_version_to_review_items(app_store_version_id: ver.id)
  submission.submit_for_review
  { submitted: true }
end

def release(app, version)
  ver = find_version(app, version) || fail!("no version #{version}")
  Spaceship::ConnectAPI.create_app_store_version_release_request(app_store_version_id: ver.id)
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
