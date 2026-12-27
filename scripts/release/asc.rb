#!/usr/bin/env ruby
# frozen_string_literal: true

# All App Store Connect calls of scripts/release/asc.sh, through Spaceship::ConnectAPI (fastlane's spaceship).
# One subcommand per run; exactly one JSON object on stdout, everything else (logs) on stderr; the key is read from the
# file path in ASC_KEY_FILE and never printed.
#
#   builds     --version 6.0.N [--group G]          -> {"builds":[{"number","state","expired"[,"in_group","external_state"]}]}   (newest upload first)
#   state      --version 6.0.N                      -> {"state": "<appStoreState>"|null}
#   beta       --version V --build B --group G --whats-new F
#                                                   -> {"already":bool,"review":"<externalBuildState>","submission_error":".."?}
#   production --version V --build B --release-type MANUAL|AFTER_APPROVAL --metadata DIR
#              (--screenshots DIR [--force-screenshots]|--keep-screenshots) --review-info YML --encryption false --third-party-content false
#              --idfa false                         -> {"submitted":true}
#   release    --version 6.0.N                      -> {"released":true}
# Env: ASC_KEY_FILE, ASC_KEY_ID, ASC_ISSUER_ID, ASC_APP_ID (bundle id org.andbible.ios; numeric app id 6774904527).
#
# Method names follow the S1 spike (s1-s2-results.md) and the installed gem (fastlane 2.241.1), which tests/test-asc-contract.rb checks. Exact appStoreState strings used by asc.sh: WAITING_FOR_REVIEW,
# IN_REVIEW, PENDING_DEVELOPER_RELEASE. Listing/screenshot upload (upload_listing) is unverified until the first real run.
# ASC strips leading zeros from build-number parts (2026.1205.071047 is stored as 2026.1205.71047): builds are chosen by
# marketing version + upload date, and a build number is only ever used exactly as ASC returned it.
# The review contact YAML keys are the gem's attribute names (contact_first_name, ..., demo_account_*, notes).

require 'digest'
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
def build_list(app, version, build_number = nil)
  Spaceship::ConnectAPI::Build.all(app_id: app.id, version: version, build_number: build_number, sort: '-uploadedDate')
end

def find_build(app, version, number)
  build_list(app, version, number).first || fail!("no build #{number} of #{version}")
end

# group_name given: every VALID, non-expired build also reports in_group (member of that beta group) and external_state
# (externalBuildState, "unknown" when unreadable), so asc.sh --require-beta can pick the build that is IN_BETA_TESTING.
# Build.all and BetaGroup#fetch_builds both walk every page (all_pages).
def builds(app, version, group_name = nil)
  list = build_list(app, version)
  group_ids = nil
  if group_name
    group = app.get_beta_groups.find { |g| g.name == group_name } || fail!("no beta group '#{group_name}'")
    group_ids = group.fetch_builds.map(&:id)
  end
  list.map do |b|
    h = { number: b.version, state: b.processing_state, expired: b.expired ? true : false }
    if group_ids && h[:state] == 'VALID' && !h[:expired]
      h[:in_group] = group_ids.include?(b.id)
      h[:external_state] = beta_review_state(b)
    end
    h
  end
end

def find_version(app, version)
  app.get_app_store_versions(filter: { versionString: version, platform: 'IOS' }).first
end

def already_submitted_error?(err)
  err.message =~ /already|STATE_ERROR|in review|waiting for/i ? true : false
end

# The beta gate state (READY_FOR_BETA_SUBMISSION / WAITING_FOR_BETA_REVIEW / IN_BETA_TESTING ...); never raises.
def beta_review_state(build)
  build.get_build_beta_details.first&.external_build_state || 'unknown'
rescue StandardError => e
  warn "reading beta review state: #{e.message}"
  'unknown'
end

# Submits the build for beta app review. Only "already submitted" is tolerated; anything else lands in result.
def submit_beta_review(build, result)
  build.post_beta_app_review_submission
rescue StandardError => e
  if already_submitted_error?(e)
    warn "beta review submission: #{e.message}"
  else
    result[:submission_error] = e.message
  end
end

def beta(app, version, build_number, group_name, notes_file)
  build = find_build(app, version, build_number)
  group = app.get_beta_groups.find { |g| g.name == group_name } || fail!("no beta group '#{group_name}'")
  if group.fetch_builds.any? { |b| b.id == build.id }
    state = beta_review_state(build)
    # Rerun after a failed review submission: in the group but never submitted -> submit again. Other states: nothing to do.
    return { already: true, review: state } unless state == 'READY_FOR_BETA_SUBMISSION'

    result = { already: false }
    submit_beta_review(build, result)
    result[:review] = beta_review_state(build)
    return result
  end

  notes = File.read(notes_file).strip
  loc = build.get_beta_build_localizations.find { |l| l.locale == 'en-US' }
  if loc
    Spaceship::ConnectAPI.patch_beta_build_localizations(localization_id: loc.id, attributes: { whatsNew: notes })
  else
    Spaceship::ConnectAPI.post_beta_build_localizations(build_id: build.id, attributes: { locale: 'en-US', whatsNew: notes })
  end
  build.add_beta_groups(beta_groups: [group])
  result = { already: false }
  submit_beta_review(build, result)
  result[:review] = beta_review_state(build)
  result
end

# UNVERIFIED until the first real run (watch egress denials for the screenshot upload hosts).
# Per locale folder in <metadata> (fastlane layout): description.txt, keywords.txt, promotional_text.txt,
# release_notes.txt, support_url.txt, marketing_url.txt go to the version localization; name.txt, subtitle.txt,
# privacy_url.txt to the app info localization. <screenshots>/<locale>/<DISPLAY_TYPE>/*.png|jpg -> one screenshot set
# per display type, replacing the shots already in the set.
VERSION_FILES = {
  'description.txt' => :description, 'keywords.txt' => :keywords, 'promotional_text.txt' => :promotionalText,
  'release_notes.txt' => :whatsNew, 'support_url.txt' => :supportUrl, 'marketing_url.txt' => :marketingUrl
}.freeze
INFO_FILES = { 'name.txt' => :name, 'subtitle.txt' => :subtitle, 'privacy_url.txt' => :privacyPolicyUrl }.freeze
SKIP_DIRS = %w[default review_information trade_representative_contact_information].freeze

def read_attrs(dir, table)
  table.each_with_object({}) do |(file, attr), attrs|
    path = File.join(dir, file)
    attrs[attr] = File.read(path).strip if File.file?(path)
  end
end

def locale_dirs(metadata_dir)
  Dir.children(metadata_dir).sort.select { |d| File.directory?(File.join(metadata_dir, d)) && !SKIP_DIRS.include?(d) }
end

def upload_listing(app, ver, metadata_dir, screenshots_dir, force_screenshots: false)
  shot_sets = { unchanged: 0, uploaded: 0 }
  locs = ver.get_app_store_version_localizations
  info_locs = nil
  locale_dirs(metadata_dir).each do |locale|
    dir = File.join(metadata_dir, locale)
    attrs = read_attrs(dir, VERSION_FILES)
    loc = locs.find { |l| l.locale == locale }
    if attrs.empty?
      # nothing to write for this locale, but its screenshots may still need a localization
    elsif loc
      loc.update(attributes: attrs)
    else
      loc = ver.create_app_store_version_localization(attributes: attrs.merge(locale: locale))
    end
    info_attrs = read_attrs(dir, INFO_FILES)
    unless info_attrs.empty?
      info = app.fetch_edit_app_info || fail!('no editable app info (name/subtitle/privacy url)')
      info_locs ||= info.get_app_info_localizations
      iloc = info_locs.find { |l| l.locale == locale }
      if iloc
        iloc.update(attributes: info_attrs)
      else
        info.create_app_info_localization(attributes: info_attrs.merge(locale: locale))
      end
    end
    next unless screenshots_dir && File.directory?(File.join(screenshots_dir, locale))

    if loc
      upload_screenshots(loc, File.join(screenshots_dir, locale), force_screenshots, shot_sets)
    else
      warn "screenshots for #{locale} skipped: no version localization (the locale has no listing text to create one)"
    end
  end
  warn "screenshot sets: #{shot_sets[:unchanged]} unchanged, #{shot_sets[:uploaded]} uploaded" if screenshots_dir
  warn_unmatched_screenshot_locales(metadata_dir, screenshots_dir)
end

# Screenshot locale folders that have no metadata folder are never visited by upload_listing: say so.
def warn_unmatched_screenshot_locales(metadata_dir, screenshots_dir)
  return unless screenshots_dir && File.directory?(screenshots_dir)

  known = locale_dirs(metadata_dir)
  Dir.children(screenshots_dir).sort.each do |d|
    next unless File.directory?(File.join(screenshots_dir, d)) && !known.include?(d)

    warn "screenshots for #{d} skipped: no metadata folder #{File.join(metadata_dir, d)}"
  end
end

# store-screenshots/ios folder names -> App Store Connect screenshotDisplayType (the API names are accepted as they are).
SCREENSHOT_TYPES = { 'iphone-6.9' => 'APP_IPHONE_67', 'iphone-6.5' => 'APP_IPHONE_65', 'ipad-13' => 'APP_IPAD_PRO_3GEN_129' }.freeze

def display_type(folder)
  SCREENSHOT_TYPES[folder] || (SCREENSHOT_TYPES.value?(folder) ? folder : nil)
end

# Fails on an unknown device folder BEFORE anything is written to App Store Connect.
def validate_screenshots(dir)
  return unless dir

  Dir.glob(File.join(dir, '*', '*')).select { |d| File.directory?(d) }.sort.each do |d|
    folder = File.basename(d)
    fail!("unknown screenshot folder '#{folder}' in #{File.dirname(d)} (known: #{(SCREENSHOT_TYPES.keys + SCREENSHOT_TYPES.values).join(', ')})") unless display_type(folder)
  end
end

MAX_SHOTS_PER_SET = 10

# True when the store's set already holds exactly these files: same order, same MD5 (Apple keeps the uploaded file's
# checksum, also on a version that inherited its screenshots) and all processed. Anything unknown counts as different.
def same_screenshots?(old, files)
  old.all?(&:complete?) && old.map(&:source_file_checksum) == files.map { |f| Digest::MD5.file(f).hexdigest }
end

# Replaces the sets that differ from the local files; an unchanged set is left alone unless force.
def upload_screenshots(loc, dir, force, counts)
  return unless File.directory?(dir)

  sets = loc.get_app_screenshot_sets
  Dir.children(dir).sort.each do |folder|
    files = Dir.glob(File.join(dir, folder, '*.{png,jpg,jpeg}')).sort
    next if files.empty?

    type = display_type(folder) || fail!("unknown screenshot folder '#{folder}'")
    set = sets.find { |s| s.screenshot_display_type == type } ||
          loc.create_app_screenshot_set(attributes: { screenshotDisplayType: type })
    # Upload the new shots first and delete the old ones after, so a failed upload leaves the old set instead of an empty
    # one. A set holds at most 10 shots: when old and new together would not fit, clear it first (nothing else is possible).
    old = (set.app_screenshots || []).dup
    if !force && same_screenshots?(old, files)
      counts[:unchanged] += 1
      next
    end
    counts[:uploaded] += 1
    old.each(&:delete!) if old.size + files.size > MAX_SHOTS_PER_SET
    files.each { |f| set.upload_screenshot(path: f, wait_for_processing: true) }
    old.each(&:delete!) if old.size + files.size <= MAX_SHOTS_PER_SET
  end
end

def create_version(app, version)
  Spaceship::ConnectAPI.post_app_store_version(app_id: app.id, attributes: { platform: 'IOS', versionString: version }).to_models.first
rescue StandardError => e
  fail!("creating App Store version #{version} failed: #{e.message}. A 409 usually means another editable App Store " \
        'version already exists (finish, reuse or delete it in App Store Connect).')
end

# The API answers `data: null` for a version without review detail, which the gem raises as RuntimeError 'No data'.
def review_detail(ver)
  ver.fetch_app_store_review_detail
rescue RuntimeError => e
  raise unless e.message == 'No data'

  nil
end

def production(app, o)
  validate_screenshots(o[:keep_screenshots] ? nil : o[:screenshots])
  ver = find_version(app, o[:version]) || create_version(app, o[:version])
  upload_listing(app, ver, o[:metadata], o[:keep_screenshots] ? nil : o[:screenshots], force_screenshots: o[:force_screenshots])
  build = find_build(app, o[:version], o[:build])
  ver.select_build(build_id: build.id)
  ver.update(attributes: { releaseType: o[:release_type] })
  info = YAML.safe_load(File.read(o[:review_info])).transform_keys(&:to_sym)
  detail = review_detail(ver)
  detail ? detail.update(attributes: info) : ver.create_app_store_review_detail(attributes: info)
  # Answers: export compliance (o[:encryption]) is ITSAppUsesNonExemptEncryption in Info.plist, already false in the build.
  # Content rights: set only when never answered. An answered declaration is kept (App Store Connect refuses the PATCH
  # with "not acceptable for the current resource state"); a change is a manual App Store Connect edit.
  rights = o[:third_party] ? 'USES_THIRD_PARTY_CONTENT' : 'DOES_NOT_USE_THIRD_PARTY_CONTENT'
  if app.content_rights_declaration.nil?
    app.update(attributes: { contentRightsDeclaration: rights })
  else
    warn "content rights declaration: #{app.content_rights_declaration} (kept#{app.content_rights_declaration == rights ? '' : ", the run asked for #{rights}"})"
  end
  warn 'IDFA: none' unless o[:idfa]
  # Rerun safety: reuse the open (READY_FOR_REVIEW) submission instead of creating a second one.
  submission = app.get_ready_review_submission(platform: 'IOS') || app.create_review_submission(platform: 'IOS')
  begin
    submission.add_app_store_version_to_review_items(app_store_version_id: ver.id)
  rescue StandardError => e
    raise unless e.message =~ /already|exists/i

    warn "review item: #{e.message}"
  end
  submission.submit_for_review
  { submitted: true }
end

def release(app, version)
  ver = find_version(app, version) || fail!("no version #{version}")
  ver.create_app_store_version_release_request
  { released: true }
end

def parse_opts(argv)
  opts = {}
  OptionParser.new do |p|
    p.on('--version V') { |v| opts[:version] = v }
    p.on('--build B') { |v| opts[:build] = v }
    p.on('--group G') { |v| opts[:group] = v }
    p.on('--whats-new F') { |v| opts[:notes] = v }
    p.on('--release-type T') { |v| opts[:release_type] = v }
    p.on('--metadata D') { |v| opts[:metadata] = v }
    p.on('--screenshots D') { |v| opts[:screenshots] = v }
    p.on('--keep-screenshots') { opts[:keep_screenshots] = true }
    p.on('--force-screenshots') { opts[:force_screenshots] = true }
    p.on('--review-info Y') { |v| opts[:review_info] = v }
    p.on('--encryption B') { |v| opts[:encryption] = v == 'true' }
    p.on('--third-party-content B') { |v| opts[:third_party] = v == 'true' }
    p.on('--idfa B') { |v| opts[:idfa] = v == 'true' }
  end.parse!(argv)
  opts
end

# Returns the result hash (the contract test calls this with a fake connection).
def main(argv, app: nil)
  sub = argv.shift
  opts = parse_opts(argv)
  app ||= connect!
  case sub
  when 'builds' then { builds: builds(app, opts.fetch(:version), opts[:group]) }
  when 'state' then { state: find_version(app, opts.fetch(:version))&.app_store_state }
  when 'beta' then beta(app, opts.fetch(:version), opts.fetch(:build), opts.fetch(:group), opts.fetch(:notes))
  when 'production' then production(app, opts)
  when 'release' then release(app, opts.fetch(:version))
  else fail!("unknown subcommand #{sub}")
  end
end

puts JSON.generate(main(ARGV)) if $PROGRAM_NAME == __FILE__
